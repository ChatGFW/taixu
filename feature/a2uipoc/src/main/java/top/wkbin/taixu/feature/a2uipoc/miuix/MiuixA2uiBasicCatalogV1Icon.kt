/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Adapted for TaiXu: render the A2UI protocol with Miuix components.
package top.wkbin.taixu.feature.a2uipoc.miuix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.a2ui.compose.runtime.A2uiComponentScope
import androidx.a2ui.compose.ui.catalog.A2uiBasicCatalogV1
import androidx.a2ui.model.protocol.A2uiException
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.size
import top.yukonga.miuix.kmp.basic.Icon
import top.wkbin.taixu.feature.a2uipoc.miuix.MiuixA2uiDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.*
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** A Jetpack Compose Miuix implementation of the A2UI Basic Catalog `"Icon"` component. */
internal object MiuixA2uiBasicCatalogV1Icon : A2uiBasicCatalogV1.Icon {

    @Composable
    override fun A2uiComponentScope.TypedContent(
        source: A2uiBasicCatalogV1.Icon.Source,
        accessibility: A2uiBasicCatalogV1.AccessibilityAttributes?,
        modifier: Modifier,
    ) {
        val icon: ResolvedA2uiIcon? =
            when (source) {
                is A2uiBasicCatalogV1.Icon.BuiltIn -> {
                    miuixSymbolFromName(source.value)?.let(ResolvedA2uiIcon::Symbol)
                }
                is A2uiBasicCatalogV1.Icon.SvgPath -> {
                    rememberVectorFromPath(source.svgPath)?.let(ResolvedA2uiIcon::Vector)
                }
                is A2uiBasicCatalogV1.Icon.Unrecognized -> {
                    null
                }
            }

        AnimatedContent(
            modifier = modifier,
            targetState = icon,
            transitionSpec = MiuixA2uiDefaults.transitionSpec(),
            contentKey = { state ->
                if (state != null) {
                    "icon"
                } else {
                    "loading"
                }
            },
            label = "IconTransition",
        ) { state ->
            when (state) {
                null -> {
                    SideEffect(source) {
                        val errorMessage =
                            when (source) {
                                is A2uiBasicCatalogV1.Icon.BuiltIn ->
                                    "Unknown icon '${source.value}'. Expected a valid icon token or " +
                                        "an object with 'svgPath'."
                                is A2uiBasicCatalogV1.Icon.SvgPath ->
                                    "Failed to parse SVG path '${source.svgPath}'."
                                is A2uiBasicCatalogV1.Icon.Unrecognized ->
                                    "Unknown icon '${source.name}'. Expected a valid icon token or " +
                                        "an object with 'svgPath'."
                            }

                        // TODO(b/549592297): Add the path to the problematic property in the error
                        //  context once available.
                        reportError(A2uiException.A2uiRuntimeException(message = errorMessage))
                    }

                    MiuixA2uiDefaults.LoadingIndicator(modifier = Modifier.size(24.dp))
                }
                is ResolvedA2uiIcon.Symbol -> {
                    Icon(
                        painter = rememberSymbolPainter(state.value),
                        contentDescription = accessibility?.toContentDescription(),
                    )
                }
                is ResolvedA2uiIcon.Vector -> {
                    Icon(
                        imageVector = state.value,
                        contentDescription = accessibility?.toContentDescription(),
                    )
                }
            }
        }
    }
}

private sealed interface ResolvedA2uiIcon {
    data class Symbol(val value: VariableSymbol) : ResolvedA2uiIcon
    data class Vector(val value: ImageVector) : ResolvedA2uiIcon
}

@Composable
private fun rememberVectorFromPath(pathData: String): ImageVector? =
    remember(pathData) {
        runCatching {
            val viewportSize = 24f
            val pathNodes = PathParser().parsePathString(pathData).toNodes()

            ImageVector.Builder(
                    name = "SvgIcon",
                    defaultWidth = viewportSize.dp,
                    defaultHeight = viewportSize.dp,
                    viewportWidth = viewportSize,
                    viewportHeight = viewportSize,
                )
                .addPath(pathData = pathNodes, fill = DefaultSvgFill)
                .build()
        }
            .getOrNull()
    }

private val DefaultSvgFill = SolidColor(Color.Black)

private fun miuixSymbolFromName(name: String): VariableSymbol? = when (name) {
    "accountCircle" -> MiuixIcons.Symbol.ContactsCircle
    "add" -> MiuixIcons.Symbol.Add
    "arrowBack" -> MiuixIcons.Symbol.Back
    "arrowForward" -> MiuixIcons.Symbol.ChevronForward
    "attachFile" -> MiuixIcons.Symbol.Link
    "calendarToday" -> MiuixIcons.Symbol.Months
    "call" -> MiuixIcons.Symbol.Phone
    "camera" -> MiuixIcons.Symbol.TakePhoto
    "check" -> MiuixIcons.Symbol.Ok
    "close" -> MiuixIcons.Symbol.Close1
    "delete" -> MiuixIcons.Symbol.Delete
    "download" -> MiuixIcons.Symbol.Download
    "edit" -> MiuixIcons.Symbol.Edit
    "event" -> MiuixIcons.Symbol.Alarm
    "error" -> MiuixIcons.Symbol.Report
    "fastForward" -> MiuixIcons.Symbol.Forward
    "favorite" -> MiuixIcons.Symbol.FavoritesFill
    "favoriteOff" -> MiuixIcons.Symbol.Favorites
    "folder" -> MiuixIcons.Symbol.Folder
    "help" -> MiuixIcons.Symbol.Help
    "home" -> MiuixIcons.Symbol.HomeScreen
    "info" -> MiuixIcons.Symbol.Info
    "locationOn" -> MiuixIcons.Symbol.Location
    "lock" -> MiuixIcons.Symbol.Lock
    "lockOpen" -> MiuixIcons.Symbol.Unlock
    "mail" -> MiuixIcons.Symbol.Email
    "menu" -> MiuixIcons.Symbol.Sidebar
    "moreVert" -> MiuixIcons.Symbol.More
    "moreHoriz" -> MiuixIcons.Symbol.More
    "notificationsOff" -> MiuixIcons.Symbol.NotificationMuted
    "notifications" -> MiuixIcons.Symbol.Notifications
    "pause" -> MiuixIcons.Symbol.Pause
    "payment" -> MiuixIcons.Symbol.BankCards
    "person" -> MiuixIcons.Symbol.Contacts
    "phone" -> MiuixIcons.Symbol.Phone
    "photo" -> MiuixIcons.Symbol.Image
    "play" -> MiuixIcons.Symbol.Play
    "print" -> MiuixIcons.Symbol.Print
    "refresh" -> MiuixIcons.Symbol.Refresh
    "rewind" -> MiuixIcons.Symbol.Back
    "search" -> MiuixIcons.Symbol.Search
    "send" -> MiuixIcons.Symbol.Send
    "settings" -> MiuixIcons.Symbol.Settings
    "share" -> MiuixIcons.Symbol.Share
    "shoppingCart" -> MiuixIcons.Symbol.Store
    "skipNext" -> MiuixIcons.Symbol.Forward
    "skipPrevious" -> MiuixIcons.Symbol.Back
    "star" -> MiuixIcons.Symbol.Unstar
    "starHalf" -> MiuixIcons.Symbol.Starred
    "starOff" -> MiuixIcons.Symbol.Starred
    "stop" -> MiuixIcons.Symbol.Pause
    "upload" -> MiuixIcons.Symbol.UploadCloud
    "visibility" -> MiuixIcons.Symbol.Show
    "visibilityOff" -> MiuixIcons.Symbol.Hide
    "volumeDown" -> MiuixIcons.Symbol.VolumeUp
    "volumeMute" -> MiuixIcons.Symbol.VolumeOff
    "volumeOff" -> MiuixIcons.Symbol.VolumeOff
    "volumeUp" -> MiuixIcons.Symbol.VolumeUp
    "warning" -> MiuixIcons.Symbol.Report
    else -> null
}
