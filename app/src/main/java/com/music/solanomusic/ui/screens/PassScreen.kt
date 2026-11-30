// SPDX-License-Identifier: GPL-3.0-or-later
package com.music.solanomusic.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.solanomusic.R
import com.music.solanomusic.data.model.Account
import com.music.solanomusic.ui.icons.SfIcons
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.Random

/** The three looks of the pass. */
internal enum class PassLevel { BLACK, GOLD, SILVER }

/**
 * Which pass a name gets, decided from the name alone:
 *  - **Black** (App Creator): "SolanoMaster26", "SolanoMaster27" (also written with
 *    spaces) and "César Solano" as the two words together.
 *  - **Gold** (Founder member): "Ruben", "Andrea", "Katy", "Soli" and "Cris1017","Eliza"
 *    by their first word, so a surname does not matter.
 *  - **Silver**: everybody else.
 * Case and accents never matter. It is a cosmetic badge drawn on this device only;
 * nothing is unlocked by it.
 */
internal object PassTier {
    private val BLACK_NAMES = setOf("solanomaster26", "solanomaster27")
    private val GOLD_NAMES = setOf("ruben", "andrea", "katy", "soli", "cris1017","Eliza")
    private const val CREATOR_FULL_NAME = "cesar solano"

    fun levelOf(name: String?): PassLevel {
        val clean = normalize(name ?: return PassLevel.SILVER)
        if (clean.isEmpty()) return PassLevel.SILVER
        val first = clean.split(Regex("\\s+")).first()
        val squashed = clean.replace(" ", "")
        val creator = first in BLACK_NAMES ||
            BLACK_NAMES.any { squashed.startsWith(it) } ||
            clean == CREATOR_FULL_NAME || clean.startsWith("$CREATOR_FULL_NAME ")
        return when {
            creator -> PassLevel.BLACK
            first in GOLD_NAMES -> PassLevel.GOLD
            else -> PassLevel.SILVER
        }
    }

    /** Lower-case, accents stripped: "Rubén" and "ruben" are the same name. */
    private fun normalize(value: String): String =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
}

private const val PREFS = "pass"
private const val KEY_NUMBER = "number"
private const val KEY_NAME = "name"
private const val MAX_NAME = 24
private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

private val PurpleCore = Color(0xFF6B2FA0)
private val PurpleMid = Color(0xFF3A1766)
private val PurpleEdge = Color(0xFF1E0B3A)
private val Gold = Color(0xFFF5C451)
private val GoldLight = Color(0xFFF8D77A)
private val GoldDeep = Color(0xFFD9A62E)
private val GoldInk = Color(0xFF3A2800)
private val SilverLight = Color(0xFFE9ECF1)
private val SilverDeep = Color(0xFFAEB4BF)
private val SilverInk = Color(0xFF22252B)

/** The pass number is made once, kept on this device, and never sent anywhere. */
private fun passNumber(context: Context): String {
    val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    prefs.getString(KEY_NUMBER, null)?.takeIf { it.length == 11 }?.let { return it }
    val random = SecureRandom()
    val fresh = (0 until 3).joinToString("-") {
        buildString { repeat(3) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
    }
    prefs.edit().putString(KEY_NUMBER, fresh).apply()
    return fresh
}

/** The name chosen on the pass, if any. It wins over the account's name and never leaves this device. */
private fun chosenName(context: Context): String? =
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(KEY_NAME, null)?.takeIf { it.isNotBlank() }

/** On a fresh launch: says hello to the name picked on the pass. Nothing if none was picked. */
fun showPassGreeting(context: Context) {
    val name = chosenName(context) ?: return
    android.widget.Toast.makeText(
        context,
        context.getString(R.string.pass_greeting, name),
        android.widget.Toast.LENGTH_SHORT,
    ).show()
}

private fun saveChosenName(context: Context, value: String?) {
    val clean = value?.trim()?.replace(Regex("\\s+"), " ")?.take(MAX_NAME)?.takeIf { it.isNotEmpty() }
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
        if (clean == null) remove(KEY_NAME) else putString(KEY_NAME, clean)
    }.apply()
}

private fun memberYear(context: Context): Int = try {
    val installed = context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
    Calendar.getInstance().apply { timeInMillis = installed }.get(Calendar.YEAR)
} catch (_: Exception) {
    Calendar.getInstance().get(Calendar.YEAR)
}

/** A 5x5 mirrored dot pattern drawn from the pass number, so every pass looks its own. */
private fun dotPattern(seed: String): Array<BooleanArray> {
    val random = Random(seed.hashCode().toLong())
    val grid = Array(5) { BooleanArray(5) }
    for (row in 0 until 5) {
        for (col in 0 until 3) {
            val on = random.nextInt(100) < 55
            grid[row][col] = on
            grid[row][4 - col] = on
        }
    }
    if (grid.none { r -> r.any { it } }) grid[2][2] = true
    return grid
}

/** Turns a piece of text a quarter turn so it reads bottom to top along the stub. */
private fun Modifier.vertical(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(maxWidth = Constraints.Infinity))
    layout(placeable.height, placeable.width) {
        placeable.place(
            x = -(placeable.width / 2 - placeable.height / 2),
            y = -(placeable.height / 2 - placeable.width / 2),
        )
    }
}.rotate(-90f)

/** Settings → Pass: a listening ID card, printed on this device only. */
@Composable
fun PassScreen(
    account: Account?,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val number = remember { passNumber(context) }
    val year = remember { memberYear(context) }
    var chosen by remember { mutableStateOf(chosenName(context)) }
    var editing by remember { mutableStateOf(false) }
    val accountName = account?.name?.takeIf { it.isNotBlank() }
    // What the pass says: the name picked here, else the account's, else just the app.
    val shownName = chosen ?: accountName ?: "SolanoMusic"
    // The look goes by the name the pass shows.
    val level = remember(shownName) { PassTier.levelOf(shownName) }
    val initial = remember(shownName) {
        shownName.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "S"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.pass_title))
        PassCard(name = shownName, number = number, year = year, initial = initial, level = level)
        Text(
            text = stringResource(R.string.pass_footer),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
        )
        SettingsGroup(footer = stringResource(R.string.pass_name_footer), topSpacing = 0.dp) {
            SettingsRow(
                icon = SfIcons.Person,
                title = stringResource(R.string.pass_name_title),
                subtitle = chosen ?: accountName ?: stringResource(R.string.pass_name_unset),
                onClick = { editing = true },
            )
        }
    }

    if (editing) {
        NameDialog(
            initial = chosen ?: accountName.orEmpty(),
            canReset = chosen != null,
            onSave = {
                saveChosenName(context, it)
                chosen = chosenName(context)
                editing = false
            },
            onReset = {
                saveChosenName(context, null)
                chosen = null
                editing = false
            },
            onDismiss = { editing = false },
        )
    }
}

@Composable
private fun NameDialog(
    initial: String,
    canReset: Boolean,
    onSave: (String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pass_name_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(MAX_NAME) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.pass_name_hint)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.pass_name_save))
            }
        },
        dismissButton = {
            Row {
                if (canReset) {
                    TextButton(onClick = onReset) { Text(stringResource(R.string.pass_name_reset)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.pass_name_cancel)) }
            }
        },
    )
}

@Composable
private fun PassCard(name: String, number: String, year: Int, initial: String, level: PassLevel) {
    val shape = RoundedCornerShape(28.dp)
    val black = level == PassLevel.BLACK
    // Black is black with gold lettering; the other two keep the purple ticket.
    val ink = if (black) Gold else Color.White
    val dim = if (black) Gold.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.55f)
    val background = if (black) {
        listOf(Color(0xFF1E1E1E), Color(0xFF0C0C0C), Color.Black)
    } else {
        listOf(PurpleCore, PurpleMid, PurpleEdge)
    }
    val ringColor = if (black) Gold.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.06f)
    val tearColor = if (black) Gold.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.28f)
    val stubColor = if (black) Gold.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.28f)
    val accent = if (level == PassLevel.SILVER) Color.White else Gold
    val pattern = remember(number) { dotPattern(number) }

    Row(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .height(226.dp)
            .clip(shape)
            .drawBehind {
                val center = Offset(size.width * 0.62f, size.height * 0.42f)
                drawRect(
                    brush = Brush.radialGradient(
                        colors = background,
                        center = center,
                        radius = size.width * 0.8f,
                    ),
                )
                for (ring in listOf(0.22f, 0.42f, 0.62f)) {
                    drawCircle(
                        color = ringColor,
                        radius = size.width * ring,
                        center = center,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
                drawCircle(
                    color = if (black) Gold else Color(0xFFA78BFA),
                    radius = 4.dp.toPx(),
                    center = Offset(size.width - 18.dp.toPx(), 18.dp.toPx()),
                )
            },
    ) {
        // The stub: the vertical label, and a dot pattern that belongs to this pass.
        Column(
            modifier = Modifier
                .width(86.dp)
                .fillMaxHeight()
                .background(stubColor)
                .padding(vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(Modifier.size(width = 14.dp, height = 112.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.pass_stub).uppercase(),
                    color = dim,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.vertical(),
                )
            }
            Canvas(Modifier.size(50.dp)) {
                val cell = size.width / 5f
                for (row in 0 until 5) {
                    for (col in 0 until 5) {
                        if (pattern[row][col]) {
                            drawRect(
                                color = ink,
                                topLeft = Offset(col * cell + cell * 0.2f, row * cell + cell * 0.2f),
                                size = Size(cell * 0.6f, cell * 0.6f),
                            )
                        }
                    }
                }
            }
        }

        // The tear line between stub and ticket.
        Canvas(Modifier.width(2.dp).fillMaxHeight()) {
            drawLine(
                color = tearColor,
                start = Offset(size.width / 2f, 0f),
                end = Offset(size.width / 2f, size.height),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(34.dp).clip(CircleShape).background(if (black) Gold else Color.White),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = initial,
                        color = if (black) Color.Black else PurpleEdge,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = name.uppercase(),
                    color = ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                // The badge at the top: Black, Gold, or a silver Member.
                Text(
                    text = stringResource(
                        when (level) {
                            PassLevel.BLACK -> R.string.pass_tier_black
                            PassLevel.GOLD -> R.string.pass_tier_gold
                            PassLevel.SILVER -> R.string.pass_chip_member
                        },
                    ).uppercase(),
                    color = when (level) {
                        PassLevel.BLACK -> Gold
                        PassLevel.GOLD -> GoldInk
                        PassLevel.SILVER -> SilverInk
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.5.sp,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            when (level) {
                                PassLevel.BLACK -> Brush.horizontalGradient(listOf(Color.Black, Color.Black))
                                PassLevel.GOLD -> Brush.horizontalGradient(listOf(GoldLight, GoldDeep))
                                PassLevel.SILVER -> Brush.horizontalGradient(listOf(SilverLight, SilverDeep))
                            },
                        )
                        .then(if (black) Modifier.border(1.dp, Gold, RoundedCornerShape(50)) else Modifier)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }

            Text(
                text = "SolanoMusic",
                color = accent,
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1).sp,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )

            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(ink.copy(alpha = 0.18f)),
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth()) {
                    PassField(stringResource(R.string.pass_number_label), number, Modifier.weight(1.55f), dim, ink)
                    PassField(
                        stringResource(R.string.pass_tier_label),
                        stringResource(
                            when (level) {
                                PassLevel.BLACK -> R.string.pass_tier_black
                                PassLevel.GOLD -> R.string.pass_tier_gold
                                PassLevel.SILVER -> R.string.pass_tier_silver
                            },
                        ),
                        Modifier.weight(1f),
                        dim,
                        if (level == PassLevel.SILVER) SilverLight else Gold,
                    )
                    PassField(stringResource(R.string.pass_member_label), year.toString(), Modifier.weight(0.9f), dim, ink)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(
                        when (level) {
                            PassLevel.BLACK -> R.string.pass_creator
                            PassLevel.GOLD -> R.string.pass_founder
                            PassLevel.SILVER -> R.string.pass_this_device
                        },
                    ).uppercase(),
                    color = if (level == PassLevel.SILVER) dim else Gold,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.5.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun PassField(
    label: String,
    value: String,
    modifier: Modifier,
    labelColor: Color,
    valueColor: Color,
) {
    Column(modifier) {
        Text(
            text = label.uppercase(),
            color = labelColor,
            fontSize = 8.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.2.sp,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
