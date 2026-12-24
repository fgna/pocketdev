package de.fgna.pocketdev

import androidx.lifecycle.ViewModelProvider

/** AndroidX keeps the first application of the process, so later tests would see the settings of earlier ones. */
internal fun forgetEarlierApplication() =
    ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").apply { isAccessible = true }.set(null, null)
