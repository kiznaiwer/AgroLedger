package com.example.agroledger.data.local

import androidx.room.TypeConverter
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class SeasonConverters {
    @TypeConverter
    fun uuidToText(value: UUID): String = value.toString()

    @TypeConverter
    fun textToUuid(value: String): UUID = UUID.fromString(value)

    @TypeConverter
    fun dateToEpochDay(value: LocalDate): Long = value.toEpochDay()

    @TypeConverter
    fun epochDayToDate(value: Long): LocalDate = LocalDate.ofEpochDay(value)

    @TypeConverter
    fun instantToText(value: Instant): String = value.toString()

    @TypeConverter
    fun textToInstant(value: String): Instant = Instant.parse(value)
}
