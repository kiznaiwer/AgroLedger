package com.example.agroledger.data.mapper

import com.example.agroledger.data.local.SaleDataException
import com.example.agroledger.data.local.SaleDetails
import com.example.agroledger.data.local.SaleDetailsRow
import com.example.agroledger.data.local.SaleRow
import com.example.agroledger.data.local.SeasonConverters
import com.example.agroledger.data.local.VersionedSale
import com.example.agroledger.domain.model.Sale
import java.time.DateTimeException

private val converters = SeasonConverters()

private fun storedUuid(text: String) = converters.textToUuid(text).also {
    require(it.toString().equals(text, ignoreCase = true)) { "Invalid UUID" }
}

internal fun SaleRow.toVersionedSale(): VersionedSale = try {
    require(integerFieldsValid) { "Invalid integer storage" }
    require(revision >= 1) { "Invalid revision: $revision" }
    val sale = Sale(
        id = storedUuid(id),
        cycleId = storedUuid(cycleId),
        weightGrams = weightGrams,
        priceKopecksPerKg = priceKopecksPerKg,
        date = converters.epochDayToDate(date),
        comment = comment,
        createdAt = converters.textToInstant(createdAt),
        updatedAt = converters.textToInstant(updatedAt),
    )
    VersionedSale(sale, revision)
} catch (error: IllegalArgumentException) {
    throw SaleDataException(id, error)
} catch (error: DateTimeException) {
    throw SaleDataException(id, error)
}

internal fun SaleDetailsRow.toDetails(): SaleDetails {
    val entry = sale.toVersionedSale()
    val cycle = source ?: throw SaleDataException(sale.id, IllegalStateException("Missing source cycle"))
    return SaleDetails(entry, cycle.toDomain())
}
