/*
 * Copyright 2025 Narra Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.mienaiknife.narra.ui.screens

import androidx.annotation.RawRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.mienaiknife.narra.R
import com.mienaiknife.narra.ui.components.BottomNavBar
import com.mienaiknife.narra.ui.components.NarraListItem
import com.mienaiknife.narra.ui.components.SettingsScaffold
import com.mienaiknife.narra.ui.theme.NarraTheme

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val libraries = listOf(
        Library("Android Jetpack", "Google", "Apache 2.0"),
        Library("Apache Commons Compress", "Apache Software Foundation", "Apache 2.0"),
        Library(
            "CMU Flite letter-to-sound rules",
            "Carnegie Mellon University / Sun Microsystems",
            "BSD-style",
            R.raw.license_freetts,
        ),
        Library("Coil", "Coil Contributors", "Apache 2.0"),
        Library("Dagger Hilt", "Google", "Apache 2.0"),
        Library("DataStore", "Google", "Apache 2.0"),
        Library("Epublib", "Paul Siegmann / Position Development", "LGPL-3.0", R.raw.license_epublib),
        Library("Jetpack Compose", "Google", "Apache 2.0"),
        Library("Jetpack Glance", "Google", "Apache 2.0"),
        Library("Jsoup", "Jonathan Hedley", "MIT"),
        Library("Kotlin", "JetBrains", "Apache 2.0"),
        Library("Kotlin Coroutines", "JetBrains", "Apache 2.0"),
        Library("Media3", "Google", "Apache 2.0"),
        Library("Montreal Forced Aligner English model", "Montreal Corpus Tools", "CC BY 4.0"),
        Library("Navigation Compose", "Google", "Apache 2.0"),
        Library("OkHttp", "Square", "Apache 2.0"),
        Library("ONNX Runtime", "Microsoft", "MIT"),
        Library("OpenDyslexic 3", "Abbie Gonzalez", "SIL OFL 1.1", R.raw.license_opendyslexic),
        Library("Readability4J", "dankito", "Apache 2.0"),
        Library("Room Persistence Library", "Google", "Apache 2.0"),
        Library("RSS Parser", "Marco Gomiero", "Apache 2.0"),
        Library("Sherpa-ONNX", "k2-fsa", "Apache 2.0"),
        Library("SQLCipher for Android", "Zetetic LLC", "BSD-3-Clause"),
        Library("WorkManager", "Google", "Apache 2.0"),
    ).sortedBy { it.name }

    LicensesContent(libraries = libraries, onBack = onBack)
}

@Composable
fun LicensesContent(libraries: List<Library>, onBack: () -> Unit) {
    var selectedLibrary by remember { mutableStateOf<Library?>(null) }

    SettingsScaffold(
        title = stringResource(R.string.reader_menu_licenses),
        onBack = onBack,
        horizontalPadding = 0.dp,
    ) {
        libraries.forEach { library ->
            val openLabel = stringResource(R.string.licenses_view_full_text)
            NarraListItem(
                title = library.name,
                subtitle = "${library.author}${stringResource(R.string.separator_bullet)}${library.license}",
                modifier = if (library.licenseTextResId != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = openLabel) {
                        selectedLibrary = library
                    }
                } else {
                    Modifier
                },
                trailingContent = if (library.licenseTextResId != null) {
                    {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                        )
                    }
                } else {
                    null
                },
            )
        }
    }

    selectedLibrary?.let { library ->
        val licenseTextResId = library.licenseTextResId
        if (licenseTextResId != null) {
            LicenseTextDialog(
                library = library,
                text = rememberLicenseText(licenseTextResId),
                onDismiss = { selectedLibrary = null },
            )
        }
    }
}

@Composable
private fun LicenseTextDialog(
    library: Library,
    text: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(library.name) },
        text = {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
}

@Composable
private fun rememberLicenseText(@RawRes resId: Int): String {
    val resources = LocalResources.current
    return remember(resId) {
        resources.openRawResource(resId).bufferedReader().use { it.readText() }
    }
}

data class Library(
    val name: String,
    val author: String,
    val license: String,
    @RawRes val licenseTextResId: Int? = null,
)

@PreviewLightDark
@Composable
fun LicensesScreenPreview() {
    val navController = rememberNavController()
    val sampleLibraries = listOf(
        Library("Android Jetpack", "Google", "Apache 2.0"),
        Library("Kotlin", "JetBrains", "Apache 2.0"),
        Library("Epublib", "Paul Siegmann / Position Development", "LGPL-3.0", R.raw.license_epublib),
    )
    NarraTheme(dynamicColor = false) {
        Scaffold(
            bottomBar = { BottomNavBar(navController) },
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                LicensesContent(
                    libraries = sampleLibraries,
                    onBack = {},
                )
            }
        }
    }
}
