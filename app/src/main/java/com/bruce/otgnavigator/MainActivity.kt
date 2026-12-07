package com.bruce.otgnavigator

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import org.json.JSONObject

class MainActivity : AppCompatActivity(), SerialInputOutputManager.Listener {

    private lateinit var webView: WebView
    private lateinit var usbManager: UsbManager
    private lateinit var vibrator: Vibrator

    private val portLock = Any()
    private var serialPort: UsbSerialPort? = null
    private var ioManager: SerialInputOutputManager? = null
    private var activeDeviceId: Int = -1
    private var activeVendorId: Int = 0
    private var lastStatusConnected: Boolean = false
    private var lastStatusLabel: String = "Desconectado"
    private var pageReady: Boolean = false
    private var receiverRegistered: Boolean = false

    companion object {
        private const val ACTION_USB_PERMISSION = "com.bruce.otgnavigator.USB_PERMISSION"
        private const val BAUD_RATE = 115200
        private const val VID_ESPRESSIF = 0x303A
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val device = extractUsbDevice(intent)
                    if (granted && device != null) {
                        openDevice(device)
                    } else {
                        notifyStatus(false, "Permissao USB negada", 0)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val detached = extractUsbDevice(intent)
                    if (detached == null || detached.deviceId == activeDeviceId) {
                        disconnectPort("USB desconectado")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    connectFirstAvailable()
                }
            }
        }
    }

    private fun extractUsbDevice(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        webView = WebView(this).apply {
            setBackgroundColor(0xFF080B10.toInt())
            overScrollMode = View.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pageReady = true
                    if (serialPort != null) {
                        notifyStatus(lastStatusConnected, lastStatusLabel, activeVendorId)
                    } else {
                        connectFirstAvailable()
                    }
                }
            }
            addJavascriptInterface(UsbBridge(), "AndroidUSB")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("window.onAndroidBack ? window.onAndroidBack() : false;") { result ->
                    if (result != "true") {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            this,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            connectFirstAvailable()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        sendRawDirect("display stop\r\n")
        disconnectPort(null)
        if (receiverRegistered) {
            unregisterReceiver(usbReceiver)
            receiverRegistered = false
        }
    }

    private fun findDriver(): UsbSerialDriver? {
        val defaultDrivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        defaultDrivers.firstOrNull { it.device.vendorId == VID_ESPRESSIF }?.let { return it }

        val customTable = ProbeTable()
        for (device in usbManager.deviceList.values) {
            if (device.vendorId == VID_ESPRESSIF) {
                customTable.addProduct(device.vendorId, device.productId, CdcAcmSerialDriver::class.java)
            }
        }
        val customDrivers = UsbSerialProber(customTable).findAllDrivers(usbManager)
        if (customDrivers.isNotEmpty()) return customDrivers[0]

        return defaultDrivers.firstOrNull()
    }

    private fun connectFirstAvailable() {
        val driver = findDriver()
        if (driver == null) {
            notifyStatus(false, "Nenhum ESP32 detectado via OTG", 0)
            return
        }
        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val permIntent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
            val pi = PendingIntent.getBroadcast(this, 0, permIntent, flags)
            usbManager.requestPermission(device, pi)
            notifyStatus(false, "Aguardando permissao USB...", device.vendorId)
            return
        }
        openDevice(device, driver)
    }

    private fun openDevice(device: UsbDevice, existingDriver: UsbSerialDriver? = null) {
        synchronized(portLock) {
            disconnectPortLocked(null)
            val driver = existingDriver
                ?: UsbSerialProber.getDefaultProber().probeDevice(device)
                ?: CdcAcmSerialDriver(device)
            val connection = usbManager.openDevice(device)
            if (connection == null) {
                notifyStatus(false, "Falha ao abrir conexao USB", device.vendorId)
                return
            }
            val port = driver.ports.firstOrNull()
            if (port == null) {
                connection.close()
                notifyStatus(false, "Nenhuma porta serial encontrada", device.vendorId)
                return
            }
            try {
                port.open(connection)
                port.setParameters(BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                try {
                    if (device.vendorId == VID_ESPRESSIF) {
                        port.dtr = true
                        port.rts = false
                    } else {
                        port.dtr = false
                        port.rts = false
                    }
                } catch (_: Exception) {
                }
                serialPort = port
                activeDeviceId = device.deviceId
                activeVendorId = device.vendorId
                ioManager = SerialInputOutputManager(port, this).also { it.start() }
                val label = device.productName?.takeIf { it.isNotBlank() }
                    ?: String.format("USB %04X:%04X", device.vendorId, device.productId)
                notifyStatus(true, label, device.vendorId)
            } catch (e: Exception) {
                disconnectPortLocked("Erro USB: ${e.message}")
            }
        }
    }

    private fun disconnectPort(reason: String?) {
        synchronized(portLock) {
            disconnectPortLocked(reason)
        }
    }

    private fun disconnectPortLocked(reason: String?) {
        ioManager?.let {
            it.listener = null
            it.stop()
        }
        ioManager = null
        try {
            serialPort?.close()
        } catch (_: Exception) {
        }
        serialPort = null
        activeDeviceId = -1
        activeVendorId = 0
        if (reason != null) {
            notifyStatus(false, reason, 0)
        } else {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }

    private fun sendRawDirect(payload: String) {
        synchronized(portLock) {
            val port = serialPort ?: return
            try {
                port.write(payload.toByteArray(Charsets.UTF_8), 800)
            } catch (_: Exception) {
            }
        }
    }

    override fun onNewData(data: ByteArray) {
        val b64 = Base64.encodeToString(data, Base64.NO_WRAP)
        runOnUiThread {
            if (!isFinishing && !isDestroyed && pageReady) {
                webView.evaluateJavascript("window.onUsbBytes && window.onUsbBytes('$b64');", null)
            }
        }
    }

    override fun onRunError(e: Exception) {
        runOnUiThread {
            disconnectPort("Desconectado (${e.message ?: "erro IO"})")
        }
    }

    private fun notifyStatus(connected: Boolean, label: String, vendorId: Int) {
        lastStatusConnected = connected
        lastStatusLabel = label
        val safe = JSONObject.quote(label)
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (connected) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            if (pageReady) {
                webView.evaluateJavascript("window.onUsbStatus && window.onUsbStatus($connected, $safe, $vendorId);", null)
            }
        }
    }

    inner class UsbBridge {
        @JavascriptInterface
        fun connect() {
            runOnUiThread { connectFirstAvailable() }
        }

        @JavascriptInterface
        fun disconnect() {
            sendRawDirect("display stop\r\n")
            disconnectPort("Desconectado")
        }

        @JavascriptInterface
        fun vibrate(ms: Long) {
            try {
                if (vibrator.hasVibrator()) {
                    val dur = ms.coerceIn(5L, 120L)
                    vibrator.vibrate(VibrationEffect.createOneShot(dur, VibrationEffect.DEFAULT_AMPLITUDE))
                }
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun sendText(cmd: String) {
            val bytes = (cmd + "\r\n").toByteArray(Charsets.UTF_8)
            synchronized(portLock) {
                val port = serialPort ?: return
                try {
                    port.write(bytes, 1000)
                } catch (e: Exception) {
                    runOnUiThread { disconnectPort("Erro envio: ${e.message}") }
                }
            }
        }

        @JavascriptInterface
        fun sendBlock(headerCmd: String, body: String) {
            Thread {
                try {
                    synchronized(portLock) {
                        val port = serialPort ?: return@Thread
                        port.write((headerCmd + "\n").toByteArray(Charsets.UTF_8), 1000)
                    }
                    Thread.sleep(160)
                    val lines = body.replace("\r\n", "\n").split("\n")
                    for (line in lines) {
                        if (line == "EOF") continue
                        synchronized(portLock) {
                            val port = serialPort ?: return@Thread
                            port.write((line + "\n").toByteArray(Charsets.UTF_8), 1000)
                        }
                        Thread.sleep(8)
                    }
                    synchronized(portLock) {
                        val port = serialPort ?: return@Thread
                        port.write("EOF\n".toByteArray(Charsets.UTF_8), 1000)
                    }
                } catch (e: Exception) {
                    runOnUiThread { disconnectPort("Erro bloco: ${e.message}") }
                }
            }.start()
        }
    }
}
