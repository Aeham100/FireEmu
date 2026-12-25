package com.fireemu

import android.app.Application

/**
 * FireEmu application entry point.
 *
 * Heavy initialisation (storage scans, native-core probe) happens lazily
 * in FireEmuViewModel on background threads so cold start stays fast.
 */
class FireEmuApp : Application()
