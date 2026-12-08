/*
 * This file is part of SiteTorrent, a fork of LibreTorrent.
 *
 * SiteTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import org.proninyaroslav.libretorrent.R

/**
 * Home page dialog. Two flavours:
 * - first run: "Choose a home page" with a Skip button;
 * - settings entry (Site toolbar overflow): "Home page" with an extra
 *   "Use current page" button ([currentPageUrl], hidden when the current tab
 *   shows the built-in start page).
 *
 * An empty URL means the built-in start page. Saving stores the value via
 * [ShellPreferences.setHomePage], which also normalizes scheme-less input.
 */
@Composable
fun HomePageDialog(
    firstRun: Boolean,
    initialUrl: String,
    currentPageUrl: String?,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var url by remember { mutableStateOf(initialUrl) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .exposeTestTags()
            .testTag(if (firstRun) "home_page_dialog_first_run" else "home_page_dialog"),
        title = {
            Text(
                stringResource(
                    if (firstRun) R.string.shell_home_page_title_first_run
                    else R.string.shell_home_page_title
                )
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.shell_home_page_field)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_page_url_field")
                )
                Text(
                    text = stringResource(R.string.shell_home_page_note),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
                if (currentPageUrl != null) {
                    TextButton(
                        onClick = { url = currentPageUrl },
                        modifier = Modifier.testTag("home_page_use_current")
                    ) {
                        Text(stringResource(R.string.shell_home_page_use_current))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(url) },
                modifier = Modifier.testTag("home_page_save")
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(if (firstRun) "home_page_skip" else "home_page_cancel")
            ) {
                Text(
                    stringResource(
                        if (firstRun) R.string.shell_home_page_skip else R.string.cancel
                    )
                )
            }
        }
    )
}
