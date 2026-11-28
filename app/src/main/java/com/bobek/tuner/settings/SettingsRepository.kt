/*
 * This file is part of Tuner.
 * Copyright (C) 2026 Philipp Bobek <philipp.bobek@mailbox.org>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Tuner is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.bobek.tuner.settings

import com.bobek.tuner.data.AppNightMode
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
    fun getNightMode(): Flow<AppNightMode>

    suspend fun setNightMode(nightMode: AppNightMode)

    fun getReferencePitch(): Flow<Int>

    suspend fun setReferencePitch(referencePitch: Int)

    fun getSolfegeNotation(): Flow<Boolean>

    suspend fun setSolfegeNotation(solfegeNotation: Boolean)
}
