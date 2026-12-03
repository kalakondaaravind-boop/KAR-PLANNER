package com.kargroup.planner.data

/**
 * Whether the app shows and stores text in CAPITAL LETTERS. The Android app keeps its all-caps look;
 * the Windows app switches this off at start-up so text appears as typed (sentence / title case).
 */
object UiCase {
    @Volatile var allCaps: Boolean = true
}

/** Upper-cases only where the all-caps look is on. */
fun String.ui(): String = if (UiCase.allCaps) uppercase() else this
