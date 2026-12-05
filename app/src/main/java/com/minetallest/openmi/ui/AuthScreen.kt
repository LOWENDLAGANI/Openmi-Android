package com.minetallest.openmi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun AuthScreen(
    vm: MainViewModel,
    onLaunchCustomTab: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var isSignUp by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var blobIndex by remember { mutableIntStateOf(0) }

    val heroShapes = remember {
        listOf(
            MaterialShapes.Cookie9Sided,
            MaterialShapes.SoftBurst,
            MaterialShapes.Flower,
            MaterialShapes.Clover4Leaf,
        )
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(3200)
            blobIndex = (blobIndex + 1) % heroShapes.size
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MorphBlob(
            shapes = heroShapes,
            index = blobIndex,
            size = 96.dp,
            color = cs.primaryContainer,
        ) {
            Icon(Sym.Terminal, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(44.dp))
        }

        Spacer(Modifier.height(18.dp))
        Text(
            "Openmi",
            style = MaterialTheme.typography.displaySmallEmphasized,
            color = cs.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Fast native AI coding assistant with embedded Termux Linux",
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(Modifier.height(18.dp))
        // One-time 1M free starter tokens highlight pill
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = cs.tertiaryContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Sym.CardGiftcard, null, tint = cs.onTertiaryContainer, modifier = Modifier.size(22.dp))
                Text(
                    "New accounts include 1,000,000 free starter tokens — never expires.",
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onTertiaryContainer,
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        // Segmented Sign In / Sign Up switcher (Orion style)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(false to "Sign In", true to "Create Account").forEachIndexed { idx, (signupMode, label) ->
                val active = isSignUp == signupMode
                Surface(
                    onClick = {
                        isSignUp = signupMode
                        vm.authError = null
                        vm.authNotice = null
                    },
                    shape = rowShape(idx, 2),
                    color = if (active) cs.primaryContainer else cs.surfaceContainerHigh,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 13.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            leadingIcon = { Icon(Sym.Mail, null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            leadingIcon = { Icon(Sym.Lock, null) },
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(if (showPassword) Sym.VisibilityOff else Sym.Visibility, "Toggle password")
                }
            },
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                if (isSignUp) vm.signUp(email, password) else vm.signIn(email, password)
            }),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        vm.authError?.let { err ->
            Spacer(Modifier.height(10.dp))
            Surface(shape = RoundedCornerShape(14.dp), color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Text(err, color = cs.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
            }
        }
        vm.authNotice?.let { note ->
            Spacer(Modifier.height(10.dp))
            Surface(shape = RoundedCornerShape(14.dp), color = cs.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Text(note, color = cs.onSecondaryContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
            }
        }

        Spacer(Modifier.height(16.dp))

        CtaButton(
            text = if (isSignUp) "Create Account & Claim 1M Tokens" else "Sign In",
            icon = if (isSignUp) Sym.RocketLaunch else Sym.Login,
            loading = vm.authBusy,
            onClick = {
                if (isSignUp) vm.signUp(email, password) else vm.signIn(email, password)
            },
        )

        Spacer(Modifier.height(18.dp))

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
            Text("  or continue with  ", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
        }

        Spacer(Modifier.height(14.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = { onLaunchCustomTab(vm.oauthUrl("google")) },
                enabled = !vm.authBusy,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.weight(1f).height(50.dp),
            ) {
                Icon(Sym.Public, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Google")
            }
            FilledTonalButton(
                onClick = { onLaunchCustomTab(vm.oauthUrl("github")) },
                enabled = !vm.authBusy,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.weight(1f).height(50.dp),
            ) {
                Icon(Sym.BrandGitHub, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("GitHub")
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "Connected to Openmi Cloud (same account as Openmi CLI)",
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
