// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.movtery.noteweaver.controller

import kotlinx.coroutines.CoroutineDispatcher

/** 平台默认阻塞 IO 调度器 */
internal expect val platformIODispatcher: CoroutineDispatcher
