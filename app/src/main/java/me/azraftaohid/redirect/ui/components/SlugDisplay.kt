package me.azraftaohid.redirect.ui.components

/**
 * Slug as shown on screen. The word joiner (U+2060) stops the line breaker from leaving "/" alone on the first line.
 * Display only: build copied or shared URLs from the raw slug.
 */
fun formatDisplaySlug(slug: String): String = "/\u2060$slug"
