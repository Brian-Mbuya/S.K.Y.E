package com.jarvis.app.ui.jarvis

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/**
 * Tell the assistant where the user is.
 *
 * Called by any screen that can be asked about. Keyed on the context itself, so
 * navigating within a screen — opening a different question in the same unit —
 * republishes without the screen having to remember to.
 */
@Composable
fun PublishJarvisContext(overlay: JarvisOverlayViewModel, context: JarvisContext) {
    LaunchedEffect(context) { overlay.setContext(context) }
}
