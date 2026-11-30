package dev.mirutime.app.features.finder.domain

import dev.mirutime.app.features.library.domain.ContentType

/** Translation is a text feature; manga and video plugins never expose it. */
fun supportsPluginTranslation(
    type: ContentType,
    // Manga lettering exists only in the manga build (on-device engine + model download).
    mangaSupported: Boolean = false,
): Boolean = type == ContentType.Novel || (type == ContentType.Manga && mangaSupported)
