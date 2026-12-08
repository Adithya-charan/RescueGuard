package com.rescuegrid.ai.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.ApiException
import com.rescuegrid.ai.data.PortalPin
import com.rescuegrid.ai.data.Unlock
import com.rescuegrid.mesh.Role
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Edge-to-edge scrolling page that stays above the keyboard. */
@Composable
private fun FullPage(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(), Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Space.xl, vertical = Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) { content() }
    }
}

@Composable
private fun PortalButton(icon: Int, label: String, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.semantics { contentDescription = description },
    ) {
        Column(
            Modifier.widthIn(min = 76.dp, max = 104.dp).heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            AppIcon(icon, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Text(label, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}

@Composable
fun LanguagePicker(selected: String, onPick: (String) -> Unit) {
    Choices(listOf("en" to "English", "te" to "తెలుగు", "hi" to "हिन्दी"), selected, onPick)
}

/** First screen: the citizen's way in, with the two responder entrances kept small at the top. */
@Composable
fun Onboarding(model: RescueViewModel, onLanguageChanged: () -> Unit) {
    val settings by model.settings.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf(settings.name) }
    var phone by rememberSaveable { mutableStateOf(settings.phone) }

    FullPage {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.End)) {
            PortalButton(
                R.drawable.ic_shield, stringResource(R.string.rescue_team),
                stringResource(R.string.rescue_sign_in),
            ) { model.openPortal(Role.RESCUER) }
            PortalButton(
                R.drawable.ic_monitor, stringResource(R.string.command_centre),
                stringResource(R.string.command_sign_in),
            ) { model.openPortal(Role.OFFICER) }
        }

        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.ic_logo), contentDescription = null, modifier = Modifier.size(80.dp))
            Spacer(Modifier.height(Space.m))
            Text(
                stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge,
                textAlign = TextAlign.Center,
            )
            Muted(stringResource(R.string.headline), align = TextAlign.Center)
        }

        Text(stringResource(R.string.choose_language), style = MaterialTheme.typography.titleSmall)
        LanguagePicker(settings.language) { code ->
            if (code != settings.language) {
                model.repository.prefs.setLanguage(code)
                onLanguageChanged()
            }
        }
        Field(name, { name = it.take(60) }, stringResource(R.string.your_name))
        Field(
            phone, { phone = it.take(20) }, stringResource(R.string.your_phone),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        )
        PrimaryButton(
            stringResource(R.string.continue_label),
            onClick = { model.repository.prefs.finishOnboarding("CITIZEN", name.trim(), phone.trim()) },
        )
        TextButton(
            onClick = { model.repository.prefs.finishOnboarding("CITIZEN", "", "") },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.continue_without)) }
        Muted(stringResource(R.string.not_dispatch), Modifier.fillMaxWidth(), TextAlign.Center)
    }
}

/**
 * Sign-in for the Rescue Team and Command Centre portals. The first sign-in needs the server, which
 * issues a signed credential for an access code. After that the same phone can reopen the portal
 * offline with its PIN until the credential expires.
 */
@Composable
fun PortalSignIn(model: RescueViewModel, role: Role) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val online by model.online.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val officer = role == Role.OFFICER

    val cert = model.repository.identity.activeCert()?.takeIf { it.role.code >= role.code }
    var useCode by rememberSaveable { mutableStateOf(false) }
    val unlockOnly = cert != null && model.repository.hasPortalPin && !useCode
    // A phone enrolled before PINs existed already holds the signed credential: it only needs a PIN,
    // which works offline. Signing out removes both together, so this cannot be reached after that.
    val pinOnly = cert != null && !model.repository.hasPortalPin && !useCode

    var id by rememberSaveable { mutableStateOf("") }
    var person by rememberSaveable { mutableStateOf(settings.name) }
    // Secrets stay out of saved instance state.
    var code by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var pinAgain by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    val wrongPin = stringResource(R.string.wrong_pin)
    val waitText = stringResource(R.string.pin_wait)
    val refused = stringResource(R.string.code_refused)
    val unreachable = stringResource(R.string.server_unreachable, model.repository.api.host())
    val tooMany = stringResource(R.string.too_many_requests)
    val mismatch = stringResource(R.string.pin_mismatch)

    BackHandler { model.leavePortal() }

    fun unlock() {
        busy = true
        problem = null
        scope.launch {
            when (val result = model.repository.unlockPortal(pin)) {
                Unlock.Ok -> model.enterPortal(role)
                Unlock.WrongPin -> problem = wrongPin
                is Unlock.Wait -> {
                    val minutes = ((result.untilMs - System.currentTimeMillis()) / 60_000 + 1).coerceAtLeast(1)
                    problem = waitText.format(minutes)
                }
                Unlock.NoPin -> useCode = true
            }
            pin = ""
            busy = false
        }
    }

    fun signIn() {
        if (pin != pinAgain) {
            problem = mismatch
            return
        }
        busy = true
        problem = null
        scope.launch {
            problem = try {
                val credentialName = "${id.trim()} · ${person.trim()}".take(40).trim()
                val failure = model.repository.enroll(role, credentialName, code.trim())
                if (failure.isBlank()) {
                    model.repository.setPortalPin(pin)
                    code = ""
                    model.repository.syncSoon()
                    model.enterPortal(role)
                    null
                } else failure
            } catch (e: ApiException) {
                when (e.code) {
                    403 -> refused
                    429 -> tooMany
                    else -> e.message
                }
            } catch (e: Exception) {
                unreachable
            }
            busy = false
        }
    }

    fun choosePin() {
        if (pin != pinAgain) {
            problem = mismatch
            return
        }
        busy = true
        problem = null
        scope.launch {
            model.repository.setPortalPin(pin)
            model.enterPortal(role)
            busy = false
        }
    }

    FullPage {
        TextButton(onClick = { model.leavePortal() }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("← " + stringResource(R.string.back_to_citizen))
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            AppIcon(
                if (officer) R.drawable.ic_monitor else R.drawable.ic_shield,
                modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(Space.s))
            Text(
                stringResource(if (officer) R.string.command_sign_in else R.string.rescue_sign_in),
                style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
            )
            Muted(
                stringResource(if (officer) R.string.officers_only else R.string.responders_only),
                align = TextAlign.Center,
            )
        }

        if (!model.repository.authorityConfigured) {
            Banner(stringResource(R.string.no_authority_key), Tone.DANGER)
            return@FullPage
        }

        val digits = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
        if (unlockOnly || pinOnly) {
            Panel {
                Text(cert!!.name, style = MaterialTheme.typography.titleMedium)
                Muted(
                    stringResource(
                        R.string.valid_until,
                        DateFormat.getDateInstance().format(Date(cert.notAfter * 1000)),
                    ),
                )
            }
        }
        if (pinOnly) {
            Field(
                pin, { pin = it.filter(Char::isDigit).take(8) }, stringResource(R.string.new_pin),
                keyboardOptions = digits, visualTransformation = PasswordVisualTransformation(),
                supporting = stringResource(R.string.pin_help),
            )
            Field(
                pinAgain, { pinAgain = it.filter(Char::isDigit).take(8) }, stringResource(R.string.repeat_pin),
                keyboardOptions = digits, visualTransformation = PasswordVisualTransformation(),
            )
            problem?.let { Banner(it, Tone.DANGER) }
            PrimaryButton(
                stringResource(R.string.unlock), onClick = ::choosePin,
                enabled = !busy && PortalPin.valid(pin) && PortalPin.valid(pinAgain), icon = R.drawable.ic_lock,
            )
            TextButton(onClick = { useCode = true; problem = null }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.use_access_code))
            }
        } else if (unlockOnly) {
            Field(
                pin, { pin = it.filter(Char::isDigit).take(8) }, stringResource(R.string.pin),
                keyboardOptions = digits, visualTransformation = PasswordVisualTransformation(),
            )
            problem?.let { Banner(it, Tone.DANGER) }
            PrimaryButton(
                stringResource(R.string.unlock), onClick = ::unlock,
                enabled = !busy && PortalPin.valid(pin), icon = R.drawable.ic_lock,
            )
            TextButton(onClick = { useCode = true; problem = null }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.use_access_code))
            }
        } else {
            if (!online) Banner(stringResource(R.string.first_sign_in_online), Tone.WARNING)
            Field(
                id, { id = it.take(16) },
                stringResource(if (officer) R.string.officer_id else R.string.team_id),
            )
            Field(person, { person = it.take(24) }, stringResource(R.string.officer_name))
            Field(
                code, { code = it.take(40) }, stringResource(R.string.access_code),
                visualTransformation = PasswordVisualTransformation(),
                supporting = stringResource(R.string.access_code_help),
            )
            Field(
                pin, { pin = it.filter(Char::isDigit).take(8) }, stringResource(R.string.new_pin),
                keyboardOptions = digits, visualTransformation = PasswordVisualTransformation(),
                supporting = stringResource(R.string.pin_help),
            )
            Field(
                pinAgain, { pinAgain = it.filter(Char::isDigit).take(8) }, stringResource(R.string.repeat_pin),
                keyboardOptions = digits, visualTransformation = PasswordVisualTransformation(),
            )
            problem?.let { Banner(it, Tone.DANGER) }
            PrimaryButton(
                stringResource(if (busy) R.string.signing_in else R.string.secure_sign_in),
                onClick = ::signIn,
                enabled = !busy && id.isNotBlank() && person.trim().length >= 2 && code.isNotBlank() &&
                    PortalPin.valid(pin) && PortalPin.valid(pinAgain),
                icon = R.drawable.ic_lock,
            )
            if (cert != null && model.repository.hasPortalPin) {
                TextButton(onClick = { useCode = false; problem = null }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.use_pin))
                }
            }
        }
        Spacer(Modifier.width(1.dp))
    }
}
