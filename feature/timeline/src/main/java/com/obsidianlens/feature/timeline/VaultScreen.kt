package com.obsidianlens.feature.timeline

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.EnhancedEncryption
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.obsidianlens.core.cryptovault.VaultLockState
import com.obsidianlens.core.cryptovault.VaultPinMode
import com.obsidianlens.core.design.JetBrainsMonoFontFamily
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.R as DesignR
import com.obsidianlens.core.design.StatusPillChip
import com.obsidianlens.core.mediaindex.MediaItem

@Composable
fun VaultScreen(
    lockState: VaultLockState,
    vaultItems: List<MediaItem>,
    onDigitPress: (String) -> Unit,
    onBackspace: () -> Unit,
    onBiometricUnlock: () -> Unit,
    onLockVault: () -> Unit,
    onImportToVault: () -> Unit,
    onMediaClick: (MediaItem) -> Unit,
    onRestoreFromVault: (MediaItem) -> Unit,
    stripExifOnShare: Boolean = true,
    onToggleStripExif: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        // Top Keystore Badge Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Vault",
                style = MaterialTheme.typography.headlineLarge,
                color = colors.onSurface,
            )
            StatusPillChip(
                label = lockState.cipherSpec.algorithm,
                icon = Icons.Outlined.EnhancedEncryption,
                tint = ext.vaultLocked,
                backgroundColor = colors.background,
                borderColor = ext.vaultLocked.copy(alpha = 0.5f),
            )
        }

        AnimatedContent(
            targetState = lockState.isUnlocked,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "VaultLockTransition",
            modifier = Modifier.weight(1f),
        ) { unlocked ->
            if (!unlocked) {
                VaultLockedBody(
                    lockState = lockState,
                    onDigitPress = onDigitPress,
                    onBackspace = onBackspace,
                    onBiometricUnlock = onBiometricUnlock,
                )
            } else {
                VaultUnlockedBody(
                    lockState = lockState,
                    vaultItems = vaultItems,
                    stripExifOnShare = stripExifOnShare,
                    onToggleStripExif = onToggleStripExif,
                    onLockVault = onLockVault,
                    onImportToVault = onImportToVault,
                    onMediaClick = onMediaClick,
                    onRestoreFromVault = onRestoreFromVault,
                )
            }
        }
    }
}

@Composable
private fun VaultLockedBody(
    lockState: VaultLockState,
    onDigitPress: (String) -> Unit,
    onBackspace: () -> Unit,
    onBiometricUnlock: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val enteredLength = lockState.enteredPin.length
    val isError = lockState.hasPinError
    val headline = when (lockState.pinMode) {
        VaultPinMode.CREATE_NEW -> "Create Vault PIN"
        VaultPinMode.CONFIRM_NEW -> "Confirm Vault PIN"
        VaultPinMode.VERIFY -> "Hardware-Backed Vault"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            onClick = onBiometricUnlock,
            shape = CircleShape,
            color = colors.surface.copy(alpha = 0.9f),
            border = BorderStroke(1.dp, ext.glassBorderStrong),
            modifier = Modifier
                .size(84.dp)
                .testTag("vault_biometric_hero_button"),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Fingerprint,
                    contentDescription = stringResource(DesignR.string.cd_biometric),
                    tint = ext.vaultLocked,
                    modifier = Modifier.size(42.dp),
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(top = 16.dp),
        ) {
            Text(
                text = headline,
                style = MaterialTheme.typography.headlineMedium,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = lockState.statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) ext.trashWarning else colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = "${lockState.hardwareStatus.securityLevel.label} • ${lockState.cipherSpec.chunkSizeKb} KB AEAD",
                style = MonoSm,
                color = ext.electricBlue,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 22.dp),
        ) {
            repeat(4) { idx ->
                val filled = idx < enteredLength
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .then(
                            if (filled) {
                                Modifier.background(ext.amethyst)
                            } else {
                                Modifier
                                    .background(colors.surfaceContainer)
                                    .border(
                                        1.dp,
                                        if (isError) ext.trashWarning else colors.outline,
                                        CircleShape,
                                    )
                            },
                        ),
                )
            }
        }

        val keypadRows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
        )
        Column(
            modifier = Modifier
                .widthIn(max = 288.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            keypadRows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    row.forEach { digit ->
                        PinDigitButton(
                            digit = digit,
                            onClick = { onDigitPress(digit) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    onClick = onBiometricUnlock,
                    shape = CircleShape,
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, ext.glassBorder),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 58.dp)
                        .testTag("vault_keypad_biometric"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Fingerprint,
                            contentDescription = stringResource(DesignR.string.cd_biometric),
                            tint = ext.vaultLocked,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }

                PinDigitButton(
                    digit = "0",
                    onClick = { onDigitPress("0") },
                    modifier = Modifier.weight(1f),
                )

                Surface(
                    onClick = onBackspace,
                    shape = CircleShape,
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, ext.glassBorder),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 58.dp)
                        .testTag("vault_keypad_backspace"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Backspace,
                            contentDescription = stringResource(DesignR.string.cd_backspace),
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PinDigitButton(
    digit: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = colors.surface.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, ObsidianTheme.colors.glassBorder),
        modifier = modifier
            .heightIn(min = 58.dp)
            .testTag("pin_key_$digit"),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = digit,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 19.sp,
                color = colors.onSurface,
            )
        }
    }
}

@Composable
private fun VaultUnlockedBody(
    lockState: VaultLockState,
    vaultItems: List<MediaItem>,
    stripExifOnShare: Boolean,
    onToggleStripExif: () -> Unit,
    onLockVault: () -> Unit,
    onImportToVault: () -> Unit,
    onMediaClick: (MediaItem) -> Unit,
    onRestoreFromVault: (MediaItem) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, ext.localOffline.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LockOpen,
                        contentDescription = null,
                        tint = ext.localOffline,
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
                        Text(
                            text = "Vault Unlocked",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurface,
                        )
                        Text(
                            text = "${vaultItems.size} items • ${lockState.cipherSpec.chunkSizeKb} KB AEAD • ${lockState.encryptedVaultFileCount} .obsv",
                            style = MonoSm,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        onClick = onImportToVault,
                        shape = CircleShape,
                        color = colors.surfaceContainerHigh,
                        border = BorderStroke(1.dp, ext.glassBorder),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_import_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AddPhotoAlternate,
                                contentDescription = "Import to Vault",
                                tint = ext.electricBlue,
                                modifier = Modifier.size(18.dp),
                            )
                            Text("Add", style = MonoSm, color = ext.electricBlue)
                        }
                    }

                    Surface(
                        onClick = onLockVault,
                        shape = CircleShape,
                        color = ext.vaultLocked.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, ext.vaultLocked.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vault_lock_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = "Lock Vault",
                                tint = ext.vaultLocked,
                                modifier = Modifier.size(16.dp),
                            )
                            Text("Lock", style = MonoSm, color = ext.vaultLocked)
                        }
                    }
                }
            }
        }

        // Privacy Controls Card (Encrypted DataStore AES-GCM + One-Tap EXIF Strip + Zero Telemetry)
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.surface.copy(alpha = 0.85f),
            border = BorderStroke(1.dp, ext.glassBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Strip EXIF & GPS on Share",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "DATASTORE AES-GCM • ZERO TELEMETRY • NO CLOUD BACKUP",
                        style = MonoSm,
                        color = ext.localOffline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = stripExifOnShare,
                    onCheckedChange = { onToggleStripExif() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.background,
                        checkedTrackColor = ext.localOffline,
                        uncheckedThumbColor = colors.onSurfaceVariant,
                        uncheckedTrackColor = colors.surfaceContainer,
                    ),
                    modifier = Modifier.testTag("vault_strip_exif_switch"),
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(vaultItems, key = { it.id }) { item ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, ext.glassBorder),
                ) {
                    Column {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clickable { onMediaClick(item) },
                        ) {
                            TimelineMediaPhoto(
                                item = item,
                                contentDescription = item.title,
                                modifier = Modifier.fillMaxSize(),
                            )
                            TimelineFormatBadge(
                                badge = item.badge,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(6.dp),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.fileName,
                                    style = MonoSm,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                )
                                Text(
                                    text = item.fileSizeLabel,
                                    style = MonoSm,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            Surface(
                                onClick = { onRestoreFromVault(item) },
                                shape = CircleShape,
                                color = colors.surfaceContainerHigh,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("Unhide", style = MonoSm, color = ext.electricBlue)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
