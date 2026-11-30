package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.engine.UrlUtils
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserTypography

@Composable
fun TabCountIcon(
  count: Int,
  tint: Color,
  modifier: Modifier = Modifier,
) {
  val label = if (count > 99) "99+" else count.coerceAtLeast(1).toString()
  Surface(
    modifier = modifier.size(21.dp),
    shape = RoundedCornerShape(5.dp),
    color = Color.Transparent,
    border = BorderStroke(1.8.dp, tint),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Text(
        text = label,
        style = BrowserTypography.TabBadge.copy(fontSize = if (count > 9) 9.sp else 11.sp),
        color = tint,
      )
    }
  }
}

@Composable
fun BrandShortcutLogo(
  brandKey: String,
  title: String,
  url: String = "",
  modifier: Modifier = Modifier,
) {
  val drawableRes =
    when (brandKey.lowercase()) {
      "google" -> R.drawable.ic_brand_google
      "youtube" -> R.drawable.ic_brand_youtube
      "wikipedia" -> R.drawable.ic_brand_wikipedia
      "github" -> R.drawable.ic_brand_github
      "amazon" -> R.drawable.ic_brand_amazon
      "reddit" -> R.drawable.ic_brand_reddit
      "maps" -> R.drawable.ic_brand_maps
      else -> null
    }

  when {
    drawableRes != null -> {
      Image(
        painter = painterResource(id = drawableRes),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier.size(34.dp),
      )
    }
    brandKey.equals("add", ignoreCase = true) -> {
      Icon(
        imageVector = Icons.Rounded.Add,
        contentDescription = null,
        tint = BrowserColors.TextSecondary,
        modifier = modifier.size(28.dp),
      )
    }
    else -> {
      CustomFaviconOrMonogram(title = title, url = url, modifier = modifier)
    }
  }
}

@Composable
private fun CustomFaviconOrMonogram(
  title: String,
  url: String,
  modifier: Modifier = Modifier,
) {
  val host = remember(url) { UrlUtils.extractDisplayHost(url) }
  var loadFailed by remember(url) { mutableStateOf(host.isBlank()) }

  if (!loadFailed && host.isNotBlank()) {
    AsyncImage(
      model = "https://icons.duckduckgo.com/ip3/$host.ico",
      contentDescription = null,
      contentScale = ContentScale.Fit,
      onError = { loadFailed = true },
      modifier = modifier.size(34.dp).clip(RoundedCornerShape(8.dp)),
    )
  } else {
    val letter = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "W"
    Box(modifier = modifier.fillMaxSize().padding(4.dp), contentAlignment = Alignment.Center) {
      Text(
        text = letter,
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        color = BrowserColors.AccentPrimary,
      )
    }
  }
}
