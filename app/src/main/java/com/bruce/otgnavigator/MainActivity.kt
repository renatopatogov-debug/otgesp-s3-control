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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity(), SerialInputOutputManager.Listener {

    private lateinit var webView: WebView
    private lateinit var usbManager: UsbManager
    private lateinit var vibrator: Vibrator

    private val portLock = Any()
    private val txExecutor = Executors.newSingleThreadExecutor()
    private val destroyed = AtomicBoolean(false)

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
        private const val WRITE_TIMEOUT_MS = 1000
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
            setBackgroundColor(0xFF070A0F.toInt())
            fitsSystemWindows = true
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
        destroyed.set(true)
        super.onDestroy()
        if (activeVendorId == VID_ESPRESSIF) {
            sendRawDirect("display stop\r\n", 250)
        }
        disconnectPort(null)
        txExecutor.shutdownNow()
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
        var statusToSend: Triple<Boolean, String, Int>? = null
        synchronized(portLock) {
            disconnectPortLocked(null)
            val driver = existingDriver
                ?: UsbSerialProber.getDefaultProber().probeDevice(device)
                ?: CdcAcmSerialDriver(device)
            val connection = usbManager.openDevice(device)
            if (connection == null) {
                statusToSend = Triple(false, "Falha ao abrir conexao USB", device.vendorId)
            } else {
                val port = driver.ports.firstOrNull()
                if (port == null) {
                    connection.close()
                    statusToSend = Triple(false, "Nenhuma porta serial encontrada", device.vendorId)
                } else {
                    try {
                        port.open(connection)
                        port.setParameters(BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                        try {
                            if (device.vendorId == VID_ESPRESSIF) {
                                port.dtr = true
                                port.rts = false
                            } else {
                                // Pontes UART (CH343/CP210x): mantem DTR/RTS baixos para nao resetar a placa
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
                        statusToSend = Triple(true, label, device.vendorId)
                    } catch (e: Exception) {
                        disconnectPortLocked(null)
                        statusToSend = Triple(false, "Erro USB: ${e.message}", 0)
                    }
                }
            }
        }
        statusToSend?.let { (ok, msg, vid) -> notifyStatus(ok, msg, vid) }
    }

    private fun disconnectPort(reason: String?) {
        synchronized(portLock) {
            disconnectPortLocked(null)
        }
        if (reason != null) {
            notifyStatus(false, reason, 0)
        } else {
            runOnUiThread {
                if (!destroyed.get() && !isFinishing && !isDestroyed) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
    }

    private fun disconnectPortLocked(@Suppress("UNUSED_PARAMETER") unused: String?) {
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
    }

    private fun sendRawDirect(payload: String, timeoutMs: Int = WRITE_TIMEOUT_MS): Boolean {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        synchronized(portLock) {
            val port = serialPort ?: return false
            return try {
                port.write(bytes, timeoutMs)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onNewData(data: ByteArray) {
        if (destroyed.get() || data.isEmpty()) return
        val b64 = Base64.encodeToString(data, Base64.NO_WRAP)
        runOnUiThread {
            if (!destroyed.get() && !isFinishing && !isDestroyed && pageReady) {
                webView.evaluateJavascript("window.onUsbBytes && window.onUsbBytes('$b64');", null)
            }
        }
    }

    override fun onRunError(e: Exception) {
        if (destroyed.get()) return
        disconnectPort("Desconectado (${e.message ?: "erro IO"})")
    }

    private fun notifyStatus(connected: Boolean, label: String, vendorId: Int) {
        lastStatusConnected = connected
        lastStatusLabel = label
        val safe = JSONObject.quote(label)
        runOnUiThread {
            if (destroyed.get() || isFinishing || isDestroyed) return@runOnUiThread
            if (connected) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            if (pageReady) {
                webView.evaluateJavascript(
                    "window.onUsbStatus && window.onUsbStatus($connected, $safe, $vendorId);",
                    null
                )
            }
        }
    }

    private fun notifyAppMessage(msg: String, isError: Boolean = false) {
        val safe = JSONObject.quote(msg)
        runOnUiThread {
            if (!destroyed.get() && !isFinishing && !isDestroyed && pageReady) {
                webView.evaluateJavascript(
                    "window.onAppToast && window.onAppToast($safe, $isError);",
                    null
                )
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
            txExecutor.execute {
                sendRawDirect("display stop\r\n", 300)
                disconnectPort("Desconectado")
            }
        }

        @JavascriptInterface
        fun listDevices(): String {
            val arr = JSONArray()
            for (d in usbManager.deviceList.values) {
                arr.put(
                    JSONObject().apply {
                        put("vid", d.vendorId)
                        put("pid", d.productId)
                        put("name", d.productName ?: "")
                        put("hasPermission", usbManager.hasPermission(d))
                    }
                )
            }
            return arr.toString()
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
            if (destroyed.get()) return
            txExecutor.execute {
                val bytes = (cmd + "\r\n").toByteArray(Charsets.UTF_8)
                var errorMsg: String? = null
                synchronized(portLock) {
                    val port = serialPort ?: return@execute
                    try {
                        port.write(bytes, WRITE_TIMEOUT_MS)
                    } catch (e: Exception) {
                        errorMsg = e.message ?: "erro de escrita"
                    }
                }
                if (errorMsg != null) {
                    disconnectPort("Erro envio: $errorMsg")
                }
            }
        }

        @JavascriptInterface
        fun sendBlock(headerCmd: String, body: String) {
            if (destroyed.get()) return
            txExecutor.execute {
                try {
                    val sentHeader = sendRawDirect(headerCmd + "\n", WRITE_TIMEOUT_MS)
                    if (!sentHeader) {
                        notifyAppMessage("Nao conectado para enviar bloco.", true)
                        return@execute
                    }
                    Thread.sleep(200)
                    val lines = body.replace("\r\n", "\n").split("\n")
                    for (line in lines) {
                        if (line.trim() == "EOF") continue
                        if (!sendRawDirect(line + "\n", WRITE_TIMEOUT_MS)) {
                            notifyAppMessage("Falha durante envio da USB.", true)
                            disconnectPort("Erro envio bloco")
                            return@execute
                        }
                        Thread.sleep(6)
                    }
                    sendRawDirect("EOF\n", WRITE_TIMEOUT_MS)
                    notifyAppMessage("Envio concluido (${lines.size} linhas).", false)
                } catch (e: Exception) {
                    disconnectPort("Erro bloco: ${e.message}")
                }
            }
        }
    }
}
