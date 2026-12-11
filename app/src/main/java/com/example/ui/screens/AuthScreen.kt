package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.*
import com.example.ui.theme.*
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthScreen(
    firebaseUser: FirebaseUser?,
    profileLoadedFromCloud: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var isSigningIn by remember { mutableStateOf(false) }
    var isSavingProfile by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // Onboarding profile state (shown only after Google Sign-In if Firestore /users/{uid} does not exist yet)
    var registerName by remember(firebaseUser?.uid) { mutableStateOf(firebaseUser?.displayName.orEmpty()) }
    val accountEmail = firebaseUser?.email.orEmpty()
    var registerPhone by remember { mutableStateOf("") }
    var selectedCountry by remember { mutableStateOf("BD") }
    var isCountryMenuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(firebaseUser?.uid) {
        if (registerPhone.isBlank()) {
            val detected = DirectCommunicationHelper.readDeviceSimNumbers(context).firstOrNull()?.number
            if (!detected.isNullOrBlank()) {
                val matchedCountry = PhoneUtils.COUNTRIES.firstOrNull { detected.startsWith(it.dialCode) }
                if (matchedCountry != null) {
                    selectedCountry = matchedCountry.code
                }
                registerPhone = detected
            }
        }
    }

    var registerGender by remember { mutableStateOf("") }
    var isGenderMenuOpen by remember { mutableStateOf(false) }

    var selectedDay by remember { mutableStateOf("") }
    var selectedMonth by remember { mutableStateOf("") }
    var selectedYear by remember { mutableStateOf("") }
    var isDayMenuOpen by remember { mutableStateOf(false) }
    var isMonthMenuOpen by remember { mutableStateOf(false) }
    var isYearMenuOpen by remember { mutableStateOf(false) }
    var showNumberPublic by remember { mutableStateOf(true) }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Cyan400,
        unfocusedBorderColor = Slate800,
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedContainerColor = Slate900,
        unfocusedContainerColor = Slate900,
        cursorColor = Cyan400
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(Slate950)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentPadding = PaddingValues(
            start = 22.dp,
            end = 22.dp,
            top = 24.dp,
            bottom = 40.dp
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Branding Header
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Image(
                    painter = painterResource(id = R.drawable.logo),
                    contentDescription = "NILLBOOK Logo",
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(16.dp))
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "NILLBOOK",
                    color = Cyan400,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp
                )
                Text(
                    text = "CONNECT • IDENTIFY • COMMUNICATE",
                    color = Slate400,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 1.sp
                )
            }
        }

        if (firebaseUser == null) {
            // STEP 1: Google Sign-In Gate via Android Credential Manager
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Slate900),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, Slate800)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = "Sign in to NILLBOOK",
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Sign in with your Google account once to sync your encrypted messages, verified caller profile, contacts, and call history.",
                            color = Slate400,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Button(
                            onClick = {
                                if (!isSigningIn) {
                                    isSigningIn = true
                                    errorMessage = null
                                    scope.launch {
                                        when (val outcome = FirebaseAuthManager.signInWithGoogle(context)) {
                                            is GoogleSignInOutcome.Success -> {
                                                // Auth state observer will transition automatically
                                            }
                                            GoogleSignInOutcome.Cancelled -> {
                                                // User cancelled sheet cleanly — do not show error
                                            }
                                            GoogleSignInOutcome.NoSavedCredential -> {
                                                errorMessage = "No Google account selected. Please choose an account to continue."
                                            }
                                            is GoogleSignInOutcome.Error -> {
                                                errorMessage = outcome.message
                                            }
                                        }
                                        isSigningIn = false
                                    }
                                }
                            },
                            enabled = !isSigningIn,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Cyan400,
                                contentColor = Slate950
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .testTag("google_sign_in_button")
                        ) {
                            if (isSigningIn) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    color = Slate950,
                                    strokeWidth = 2.5.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.AccountCircle,
                                    contentDescription = "Google Sign-In",
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Continue with Google",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Icon(
                                Icons.Default.Lock,
                                contentDescription = null,
                                tint = Emerald400,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "E2EE Keys (ECDH P-256) remain strictly on your device",
                                color = Emerald400,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        } else if (!profileLoadedFromCloud) {
            // Loading existing cloud profile check
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(color = Cyan400)
                    Text("Loading your NILLBOOK profile...", color = Slate300, fontSize = 14.sp)
                }
            }
        } else {
            // STEP 2: Profile Completion for Newly Authenticated Google User
            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Complete your profile",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Signed in as ${accountEmail.ifBlank { firebaseUser.uid }}. Add your phone number to activate direct calling, SMS, and caller ID.",
                        color = Slate400,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            }

            // Full Name
            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Full name", color = Slate300, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = registerName,
                        onValueChange = { registerName = it },
                        placeholder = { Text("Enter your full name", color = Slate500, fontSize = 14.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        colors = fieldColors,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("reg_name_input")
                    )
                }
            }

            // Country Code + Phone Number
            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Phone number", color = Slate300, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.width(114.dp)) {
                            val currentCountry = PhoneUtils.COUNTRIES.find { it.code == selectedCountry }
                                ?: PhoneUtils.COUNTRIES.first()

                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { isCountryMenuOpen = true }
                                    .testTag("country_code_selector"),
                                color = Slate900,
                                border = BorderStroke(1.dp, Slate800),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${currentCountry.flag} ${currentCountry.dialCode}",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowDown,
                                        contentDescription = "Select country",
                                        tint = Slate400,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            DropdownMenu(
                                expanded = isCountryMenuOpen,
                                onDismissRequest = { isCountryMenuOpen = false },
                                modifier = Modifier
                                    .background(Slate900)
                                    .heightIn(max = 280.dp)
                            ) {
                                PhoneUtils.COUNTRIES.forEach { c ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "${c.flag}  ${c.label}",
                                                color = if (c.code == selectedCountry) Cyan400 else Slate200,
                                                fontSize = 13.sp,
                                                fontWeight = if (c.code == selectedCountry) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            selectedCountry = c.code
                                            isCountryMenuOpen = false
                                        }
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = registerPhone,
                            onValueChange = { registerPhone = it },
                            placeholder = { Text("Enter phone number", color = Slate500, fontSize = 13.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            colors = fieldColors,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("reg_phone_input")
                        )
                    }
                }
            }

            // Gender
            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Gender", color = Slate300, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { isGenderMenuOpen = true }
                                .testTag("gender_selector"),
                            color = Slate900,
                            border = BorderStroke(1.dp, Slate800),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (registerGender.isNotBlank()) registerGender else "Select gender",
                                    color = if (registerGender.isNotBlank()) Color.White else Slate500,
                                    fontSize = 14.sp
                                )
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Select gender",
                                    tint = Slate400,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = isGenderMenuOpen,
                            onDismissRequest = { isGenderMenuOpen = false },
                            modifier = Modifier
                                .background(Slate900)
                                .fillMaxWidth(0.9f)
                        ) {
                            listOf("Male", "Female", "Other", "Prefer not to say").forEach { g ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = g,
                                            color = if (registerGender == g) Cyan400 else Slate200,
                                            fontSize = 14.sp,
                                            fontWeight = if (registerGender == g) FontWeight.Bold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        registerGender = g
                                        isGenderMenuOpen = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Date of birth
            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("Date of birth", color = Slate300, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { isDayMenuOpen = true }
                                    .testTag("dob_day_selector"),
                                color = Slate900,
                                border = BorderStroke(1.dp, Slate800),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (selectedDay.isNotEmpty()) selectedDay else "Day",
                                        color = if (selectedDay.isNotEmpty()) Color.White else Slate500,
                                        fontSize = 13.sp
                                    )
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Slate400, modifier = Modifier.size(16.dp))
                                }
                            }
                            DropdownMenu(
                                expanded = isDayMenuOpen,
                                onDismissRequest = { isDayMenuOpen = false },
                                modifier = Modifier.background(Slate900).heightIn(max = 240.dp)
                            ) {
                                (1..31).forEach { d ->
                                    val dayStr = d.toString().padStart(2, '0')
                                    DropdownMenuItem(
                                        text = { Text(dayStr, color = if (selectedDay == dayStr) Cyan400 else Slate200, fontSize = 13.sp) },
                                        onClick = { selectedDay = dayStr; isDayMenuOpen = false }
                                    )
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1.35f)) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { isMonthMenuOpen = true }
                                    .testTag("dob_month_selector"),
                                color = Slate900,
                                border = BorderStroke(1.dp, Slate800),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (selectedMonth.isNotEmpty()) selectedMonth else "Month",
                                        color = if (selectedMonth.isNotEmpty()) Color.White else Slate500,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Slate400, modifier = Modifier.size(16.dp))
                                }
                            }
                            DropdownMenu(
                                expanded = isMonthMenuOpen,
                                onDismissRequest = { isMonthMenuOpen = false },
                                modifier = Modifier.background(Slate900).heightIn(max = 240.dp)
                            ) {
                                PhoneUtils.MONTHS.forEach { m ->
                                    DropdownMenuItem(
                                        text = { Text(m, color = if (selectedMonth == m) Cyan400 else Slate200, fontSize = 13.sp) },
                                        onClick = { selectedMonth = m; isMonthMenuOpen = false }
                                    )
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1.1f)) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { isYearMenuOpen = true }
                                    .testTag("dob_year_selector"),
                                color = Slate900,
                                border = BorderStroke(1.dp, Slate800),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = if (selectedYear.isNotEmpty()) selectedYear else "Year",
                                        color = if (selectedYear.isNotEmpty()) Color.White else Slate500,
                                        fontSize = 13.sp
                                    )
                                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Slate400, modifier = Modifier.size(16.dp))
                                }
                            }
                            DropdownMenu(
                                expanded = isYearMenuOpen,
                                onDismissRequest = { isYearMenuOpen = false },
                                modifier = Modifier.background(Slate900).heightIn(max = 240.dp)
                            ) {
                                (2015 downTo 1940).forEach { y ->
                                    val yStr = y.toString()
                                    DropdownMenuItem(
                                        text = { Text(yStr, color = if (selectedYear == yStr) Cyan400 else Slate200, fontSize = 13.sp) },
                                        onClick = { selectedYear = yStr; isYearMenuOpen = false }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Public Caller Directory Toggle
            item {
                Surface(
                    color = Slate900,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Slate800),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Verified Caller Directory", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text("Allow NillBook members to verify your number and send E2EE messages", color = Slate400, fontSize = 11.sp)
                        }
                        Switch(
                            checked = showNumberPublic,
                            onCheckedChange = { showNumberPublic = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = Slate950, checkedTrackColor = Cyan400)
                        )
                    }
                }
            }

            // Submit Button
            item {
                Button(
                    onClick = {
                        errorMessage = null
                        if (registerName.isBlank()) {
                            errorMessage = "Please enter your full name"
                            return@Button
                        }
                        if (registerPhone.isBlank()) {
                            errorMessage = "Please enter your phone number"
                            return@Button
                        }
                        val selectedCountryObj = PhoneUtils.COUNTRIES.find { it.code == selectedCountry }
                            ?: PhoneUtils.COUNTRIES.first()
                        val formattedPhone = PhoneUtils.toE164(registerPhone, selectedCountry)
                            ?: (selectedCountryObj.dialCode + registerPhone.trimStart('0').replace(Regex("[^0-9]"), ""))

                        val monthIndex = PhoneUtils.MONTHS.indexOf(selectedMonth)
                        val birthdayString = if (selectedYear.isNotEmpty() && monthIndex >= 0 && selectedDay.isNotEmpty()) {
                            "$selectedYear-${(monthIndex + 1).toString().padStart(2, '0')}-${selectedDay.padStart(2, '0')}"
                        } else {
                            "1996-01-01"
                        }
                        val genderValue = if (registerGender.isNotBlank()) registerGender else "Prefer not to say"

                        isSavingProfile = true
                        scope.launch {
                            val res = NillBookRepository.saveAuthenticatedUserProfile(
                                uid = firebaseUser.uid,
                                name = registerName,
                                email = accountEmail,
                                phone = formattedPhone,
                                gender = genderValue,
                                birthday = birthdayString,
                                showPublic = showNumberPublic
                            )
                            isSavingProfile = false
                            if (res.isSuccess) {
                                onDismiss()
                            } else {
                                errorMessage = res.exceptionOrNull()?.let { FirestoreErrorHandler.friendlyMessage(it) }
                                    ?: "Could not save your profile. Please try again."
                            }
                        }
                    },
                    enabled = !isSavingProfile,
                    colors = ButtonDefaults.buttonColors(containerColor = Cyan400, contentColor = Slate950),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("auth_submit_button")
                ) {
                    if (isSavingProfile) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Slate950)
                    } else {
                        Text("Save & Continue", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                }
            }

            item {
                TextButton(
                    onClick = {
                        scope.launch {
                            FirebaseAuthManager.signOut(context)
                        }
                    }
                ) {
                    Text("Switch Google Account", color = Slate400, fontSize = 13.sp)
                }
            }
        }

        // Error Banner
        if (errorMessage != null) {
            item {
                Surface(
                    color = Red400.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, Red400.copy(alpha = 0.4f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = Red400, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(errorMessage ?: "", color = Red400, fontSize = 13.sp)
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(120.dp))
        }
    }
}
