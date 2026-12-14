package com.aniket.melodify.app.ui.settings

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Build
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.aniket.melodify.app.R
import com.aniket.melodify.app.ui.common.ExpressiveModalSheet
import com.aniket.melodify.app.widget.NowPlayingWidgetReceiver
import com.aniket.melodify.app.widget.wave.WaveWidgetProviders

@Composable
internal fun HomeWidgetsSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val manager = remember(context) { AppWidgetManager.getInstance(context) }
    val canPin = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        runCatching { manager.isRequestPinAppWidgetSupported }.getOrDefault(false)
    val providers = remember(context) {
        listOf(ComponentName(context, NowPlayingWidgetReceiver::class.java) to R.string.widget_description) +
            WaveWidgetProviders.entries.map { entry ->
                ComponentName(context, entry.providerClass) to entry.kind.descriptionRes
            }
    }
    val labels = remember(manager, providers) {
        manager.installedProviders.associateBy { it.provider }
    }

    ExpressiveModalSheet(
        title = stringResource(R.string.melodify_home_widgets),
        icon = Icons.Rounded.Widgets,
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        if (!canPin) {
            Text(stringResource(R.string.melodify_home_widgets_launcher_hint))
        } else {
            val choices = providers.mapNotNull { (component, descriptionRes) ->
                labels[component]?.let { Triple(component, it.loadLabel(context.packageManager), descriptionRes) }
            }
            if (choices.isEmpty()) {
                Text(stringResource(R.string.melodify_home_widgets_launcher_hint))
            } else {
                SettingsGroup(rowCount = choices.size) { index, position ->
                    val (component, label, descriptionRes) = choices[index]
                    SettingsActionCard(
                        icon = Icons.Rounded.Widgets,
                        iconContainer = MaterialTheme.colorScheme.secondaryContainer,
                        iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                        title = label,
                        subtitle = stringResource(descriptionRes),
                        position = position,
                        onClick = {
                            val requested = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                runCatching { manager.requestPinAppWidget(component, null, null) }.getOrDefault(false)
                            } else false
                            if (requested) onDismiss()
                            else Toast.makeText(context, R.string.melodify_home_widgets_launcher_hint, Toast.LENGTH_LONG).show()
                        },
                    )
                }
            }
        }
    }
}
