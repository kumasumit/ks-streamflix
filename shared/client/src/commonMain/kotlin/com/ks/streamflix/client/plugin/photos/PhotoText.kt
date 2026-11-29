package com.ks.streamflix.client.plugin.photos

import androidx.compose.runtime.Composable
import com.ks.streamflix.client.resources.Res
import com.ks.streamflix.client.resources.client_photos_date
import com.ks.streamflix.client.resources.client_photos_month_april
import com.ks.streamflix.client.resources.client_photos_month_august
import com.ks.streamflix.client.resources.client_photos_month_december
import com.ks.streamflix.client.resources.client_photos_month_february
import com.ks.streamflix.client.resources.client_photos_month_january
import com.ks.streamflix.client.resources.client_photos_month_july
import com.ks.streamflix.client.resources.client_photos_month_june
import com.ks.streamflix.client.resources.client_photos_month_march
import com.ks.streamflix.client.resources.client_photos_month_may
import com.ks.streamflix.client.resources.client_photos_month_november
import com.ks.streamflix.client.resources.client_photos_month_october
import com.ks.streamflix.client.resources.client_photos_month_september
import com.ks.streamflix.client.resources.client_photos_month_year
import org.jetbrains.compose.resources.stringResource

private val MONTHS = listOf(
    Res.string.client_photos_month_january, Res.string.client_photos_month_february, Res.string.client_photos_month_march,
    Res.string.client_photos_month_april, Res.string.client_photos_month_may, Res.string.client_photos_month_june,
    Res.string.client_photos_month_july, Res.string.client_photos_month_august, Res.string.client_photos_month_september,
    Res.string.client_photos_month_october, Res.string.client_photos_month_november, Res.string.client_photos_month_december,
)

/** `2024-03` → "March 2024" in the app's language; anything else as it is. */
@Composable
fun monthName(month: String): String {
    val name = month.substringAfter('-', "").toIntOrNull()?.let { MONTHS.getOrNull(it - 1) } ?: return month
    return stringResource(Res.string.client_photos_month_year, stringResource(name), month.substringBefore('-'))
}

/** `2024-03-15T14:22:01` → "15 March 2024, 14:22"; null for anything else. */
@Composable
fun takenText(takenAt: String): String? {
    if (takenAt.length < 16) return null
    val name = takenAt.substring(5, 7).toIntOrNull()?.let { MONTHS.getOrNull(it - 1) } ?: return null
    val day = takenAt.substring(8, 10).toIntOrNull() ?: return null
    return stringResource(Res.string.client_photos_date, day.toString(), stringResource(name), takenAt.take(4), takenAt.substring(11, 16))
}
