package com.example.bleattendance

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.bleattendance.ui.theme.BLEAttendanceTheme

// Information received from a nearby BLE advertiser.
private data class BleObservation(
    val address: String,
    val name: String?,
    val rssi: Int,
    val reports: Int
)

class MainActivity : ComponentActivity() {

    companion object {
        private const val SCAN_DURATION = 20_000L
        private const val TEST_NAME = "FYP_6T_TEST"
    }

    // Application state displayed by Jetpack Compose.
    private var scanning by mutableStateOf(false)
    private var status by mutableStateOf("Ready to scan")
    private val observations = mutableStateMapOf<String, BleObservation>()

    private var activeScanner: BluetoothLeScanner? = null
    private var activeCallback: ScanCallback? = null

    private val handler = Handler(Looper.getMainLooper())

    // Automatically stop scanning after 20 seconds.
    private val scanTimeout = Runnable {
        stopScan("Scan completed (20 seconds)")
    }

    // Handle the user's response to permission requests.
    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            status = if (hasPermissions()) {
                "Permissions granted. Press Start Scan."
            } else {
                "Required permissions denied."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            BLEAttendanceTheme {
                ScannerScreen()
            }
        }
    }

    // Different Android versions require different permissions.
    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        } else {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        }
    }

    private fun hasPermissions(): Boolean {
        return requiredPermissions().all {
            checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun isLocationEnabled(): Boolean {
        val manager = getSystemService(LocationManager::class.java)
            ?: return false

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.isLocationEnabled
        } else {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    // Start a real Bluetooth Low Energy scan.
    @SuppressLint("MissingPermission")
    private fun startScan() {

        if (scanning) return

        if (!hasPermissions()) {
            permissionLauncher.launch(requiredPermissions())
            return
        }

        if (!packageManager.hasSystemFeature(
                PackageManager.FEATURE_BLUETOOTH_LE
            )
        ) {
            status = "BLE is not supported on this device."
            return
        }

        val manager = getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter

        if (adapter == null) {
            status = "Bluetooth is not supported."
            return
        }

        try {
            if (!adapter.isEnabled) {
                status = "Please enable Bluetooth."
                return
            }

            if (!isLocationEnabled()) {
                status = "Please enable Location for this test."
                return
            }

            val scanner = adapter.bluetoothLeScanner

            if (scanner == null) {
                status = "BLE scanner unavailable."
                return
            }

            observations.clear()

            // Android calls these functions when BLE results arrive.
            val callback = object : ScanCallback() {

                override fun onScanResult(
                    callbackType: Int,
                    result: ScanResult
                ) {
                    val currentCallback = this

                    runOnUiThread {
                        if (activeCallback === currentCallback) {
                            recordObservation(result)
                        }
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    val currentCallback = this

                    runOnUiThread {
                        if (activeCallback === currentCallback) {
                            stopScan("Scan failed. Error code: $errorCode")
                        }
                    }
                }
            }

            // Prioritise discovery speed during our short test.
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0L)
                .build()

            activeScanner = scanner
            activeCallback = callback
            scanning = true
            status = "Scanning for nearby BLE advertisements..."

            scanner.startScan(null, settings, callback)

            handler.postDelayed(scanTimeout, SCAN_DURATION)

        } catch (e: Exception) {
            stopScan("Unable to start scan: ${e.message}")
        }
    }

    // Process an actual advertisement received from Android.
    @SuppressLint("MissingPermission")
    private fun recordObservation(result: ScanResult) {
        try {
            val address = result.device.address
            val previous = observations[address]

            val name = result.scanRecord?.deviceName
                ?: previous?.name

            observations[address] = BleObservation(
                address = address,
                name = name,
                rssi = result.rssi,
                reports = (previous?.reports ?: 0) + 1
            )
        } catch (e: SecurityException) {
            stopScan("Bluetooth permission unavailable.")
        }
    }

    // Stop scanning and cancel the automatic timeout.
    @SuppressLint("MissingPermission")
    private fun stopScan(message: String) {

        handler.removeCallbacks(scanTimeout)

        val scanner = activeScanner
        val callback = activeCallback

        activeScanner = null
        activeCallback = null
        scanning = false

        try {
            if (scanner != null && callback != null) {
                scanner.stopScan(callback)
            }

            status = message

        } catch (e: Exception) {
            status = "Error stopping scan: ${e.message}"
        }
    }

    // Do not continue scanning when the app leaves the foreground.
    override fun onStop() {
        if (scanning) {
            stopScan("Scan stopped: app left foreground")
        }

        super.onStop()
    }

    // Jetpack Compose user interface.
    @Composable
    private fun ScannerScreen() {

        val devices = observations.values.sortedWith(
            compareByDescending<BleObservation> {
                it.name == TEST_NAME
            }.thenByDescending {
                it.rssi
            }
        )

        Scaffold { innerPadding ->

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {

                Text(
                    text = "BLE Attendance",
                    style = MaterialTheme.typography.headlineMedium
                )

                Text(
                    text = "Lecturer Mode | Prototype v0.1",
                    style = MaterialTheme.typography.titleMedium
                )

                HorizontalDivider()

                Text("Status: $status")

                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {

                    Button(
                        onClick = { startScan() },
                        enabled = !scanning
                    ) {
                        Text("Start Scan")
                    }

                    OutlinedButton(
                        onClick = { stopScan("Scan stopped manually") },
                        enabled = scanning
                    ) {
                        Text("Stop Scan")
                    }
                }

                if (scanning) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Text(
                    text = "Observed addresses: ${devices.size}",
                    style = MaterialTheme.typography.titleMedium
                )

                if (devices.isEmpty()) {
                    Text("No BLE advertisements detected yet.")
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {

                    items(
                        items = devices,
                        key = { it.address }
                    ) { device ->

                        Card(
                            modifier = Modifier.fillMaxWidth()
                        ) {

                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {

                                Text(
                                    text = device.name ?: "Unnamed BLE device",
                                    style = MaterialTheme.typography.titleMedium
                                )

                                if (device.name == TEST_NAME) {
                                    Text(
                                        text = "Target test advertiser detected",
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }

                                Text("RSSI: ${device.rssi} dBm")
                                Text("Scan reports: ${device.reports}")
                            }
                        }
                    }
                }
            }
        }
    }
}