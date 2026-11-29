/* SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors */
/* SPDX-License-Identifier: GPL-3.0-or-later */

#ifndef NOTEWEAVER_WAVEOUT_DEVICE_BRIDGE_H
#define NOTEWEAVER_WAVEOUT_DEVICE_BRIDGE_H

#include <stdint.h>
#include <wchar.h>

#ifdef __cplusplus
extern "C" {
#endif

/* All text functions return the required UTF-16 character count including the terminator; zero means failure. */
uint32_t nw_waveout_device_count(void);
uint32_t nw_waveout_query_endpoint_id(uint32_t device_id, wchar_t* output, uint32_t capacity);
uint32_t nw_waveout_default_endpoint_id(wchar_t* output, uint32_t capacity);
uint32_t nw_waveout_device_name(uint32_t device_id, wchar_t* output, uint32_t capacity);

#ifdef __cplusplus
}
#endif

#endif
