package com.example.agroledger.data.repository

import com.example.agroledger.data.local.SaleReader
import com.example.agroledger.domain.validation.StockResult

// Throw through the outer transaction so a failed postcondition cannot commit any changes.
internal suspend fun SaleReader.verifyStock(prediction: StockResult.Ready) {
    val actual = readStock(prediction.balances.keys).balances
    check(actual == prediction.balances && actual.values.all { it.signum() >= 0 }) {
        "Stock mismatch: expected ${prediction.balances}, actual $actual"
    }
}
