package you.mobius.app

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLDistanceFilterNone
import platform.CoreLocation.kCLLocationAccuracyBest
import platform.Foundation.timeIntervalSince1970
import platform.darwin.NSObject

/**
 * Location tracking with Core Location, following [LocationBridge.session]. "While using the app"
 * permission is enough for the background too: with `allowsBackgroundLocationUpdates` (and the
 * `location` background mode in Info.plist), tracking started on screen goes on in the background,
 * with the location indicator in the status bar. Used on the main thread only.
 */
internal object IosLocation {
    private val delegate = Delegate()
    private val manager: CLLocationManager by lazy {
        CLLocationManager().apply {
            delegate = this@IosLocation.delegate
            desiredAccuracy = kCLLocationAccuracyBest
            pausesLocationUpdatesAutomatically = false
        }
    }
    private val waitingForPermission = mutableListOf<() -> Unit>()
    private var observing = false
    private var intervalMillis = 0L
    private var lastRecorded = 0L

    fun start(origin: String, options: LocationOptions, done: (LocationStart) -> Unit) {
        observeSession()
        val start = {
            val status = manager.authorizationStatus
            if (status == kCLAuthorizationStatusAuthorizedWhenInUse ||
                status == kCLAuthorizationStatusAuthorizedAlways
            ) {
                LocationBridge.start(origin, options)
                done(LocationStart.Started)
            } else {
                // Also when location is off in Settings, which Core Location reports as denied.
                done(LocationStart.Denied)
            }
        }
        if (manager.authorizationStatus != kCLAuthorizationStatusNotDetermined) return start()
        waitingForPermission += start
        if (waitingForPermission.size == 1) manager.requestWhenInUseAuthorization()
    }

    private fun observeSession() {
        if (observing) return
        observing = true
        MainScope().launch { LocationBridge.session.collect { follow(it?.options) } }
    }

    private fun follow(options: LocationOptions?) {
        if (options == null) {
            manager.stopUpdatingLocation()
            manager.allowsBackgroundLocationUpdates = false
            return
        }
        // Core Location has no interval, so positions sooner than it after the last one are skipped.
        intervalMillis = options.intervalMillis
        lastRecorded = 0
        manager.distanceFilter = if (options.distanceMeters > 0) options.distanceMeters else kCLDistanceFilterNone
        manager.allowsBackgroundLocationUpdates = options.background
        manager.showsBackgroundLocationIndicator = options.background
        manager.startUpdatingLocation()
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun record(location: CLLocation) {
        if (location.horizontalAccuracy < 0) return
        val timestamp = (location.timestamp.timeIntervalSince1970 * 1000).toLong()
        if (timestamp - lastRecorded < intervalMillis) return
        lastRecorded = timestamp
        val (latitude, longitude) = location.coordinate.useContents { latitude to longitude }
        LocationBridge.record(
            Position(
                latitude = latitude,
                longitude = longitude,
                accuracy = location.horizontalAccuracy,
                altitude = location.altitude.takeIf { location.verticalAccuracy >= 0 },
                speed = location.speed.takeIf { it >= 0 },
                heading = location.course.takeIf { it >= 0 },
                timestamp = timestamp,
            ),
        )
    }

    private class Delegate :
        NSObject(),
        CLLocationManagerDelegateProtocol {
        override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
            didUpdateLocations.filterIsInstance<CLLocation>().forEach(::record)
        }

        override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
            if (manager.authorizationStatus == kCLAuthorizationStatusNotDetermined) return
            val waiting = waitingForPermission.toList()
            waitingForPermission.clear()
            waiting.forEach { it() }
        }
    }
}
