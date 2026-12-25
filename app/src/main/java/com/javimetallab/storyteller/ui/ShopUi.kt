package com.javimetallab.storyteller.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.javimetallab.shop.shop
import com.javimetallab.storyteller.BuildConfig
import com.javimetallab.storyteller.R

/** What is behind the ad while it loads. */
@Composable
fun OpeningScreen() {
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

/** The purchase that removes the ads, for the library's menu. Nothing at all in the build without them. */
@Composable
fun ShopMenuItems(onClick: () -> Unit) {
    val activity = LocalContext.current as? ComponentActivity ?: return
    val shop = shop(activity.applicationContext as Application, BuildConfig.AD_UNIT)
    val price by shop.price.collectAsStateWithLifecycle()
    val pending by shop.pending.collectAsStateWithLifecycle()
    val adChoices by shop.adChoices.collectAsStateWithLifecycle()

    price?.let {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.remove_ads, it)) },
            onClick = {
                onClick()
                shop.buy(activity)
            },
        )
    }
    if (pending) {
        DropdownMenuItem(text = { Text(stringResource(R.string.purchase_pending)) }, onClick = {}, enabled = false)
    }
    if (adChoices) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.ad_choices)) },
            onClick = {
                onClick()
                shop.showAdChoices(activity)
            },
        )
    }
}
