/* SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors */
/* SPDX-License-Identifier: GPL-3.0-or-later */

#define COBJMACROS
#include <windows.h>
#include <mmsystem.h>
#include <mmdeviceapi.h>
#include <string.h>
#include "waveout_device_bridge.h"

/* MinGW's mmsystem.h does not declare these mmddk.h driver messages. */
#define NW_DRV_QUERYFUNCTIONINSTANCEID 0x0811u
#define NW_DRV_QUERYFUNCTIONINSTANCEIDSIZE 0x0812u
#define NW_MAX_ENDPOINT_ID_BYTES 65536u

static const GUID NW_CLSID_MMDeviceEnumerator =
    {0xbcde0395, 0xe52f, 0x467c, {0x8e, 0x3d, 0xc4, 0x57, 0x92, 0x91, 0x69, 0x2e}};
static const GUID NW_IID_IMMDeviceEnumerator =
    {0xa95664d2, 0x9614, 0x4f35, {0xa7, 0x46, 0xde, 0x8d, 0xb6, 0x36, 0x17, 0xe6}};

uint32_t nw_waveout_device_count(void) {
    return (uint32_t)waveOutGetNumDevs();
}

static uint32_t copy_wide_string(const wchar_t* value, wchar_t* output, uint32_t capacity) {
    size_t required;
    if (value == NULL) return 0;
    required = wcslen(value) + 1;
    if (required > UINT32_MAX) return 0;
    if (output != NULL && capacity >= (uint32_t)required) {
        memcpy(output, value, required * sizeof(wchar_t));
    }
    return (uint32_t)required;
}

uint32_t nw_waveout_query_endpoint_id(uint32_t device_id, wchar_t* output, uint32_t capacity) {
    size_t size = 0;
    MMRESULT result = waveOutMessage(
        (HWAVEOUT)(UINT_PTR)device_id,
        NW_DRV_QUERYFUNCTIONINSTANCEIDSIZE,
        (DWORD_PTR)&size,
        0
    );
    if (result != MMSYSERR_NOERROR || size < sizeof(wchar_t) || size > NW_MAX_ENDPOINT_ID_BYTES) {
        return 0;
    }

    {
        uint32_t required = (uint32_t)(size / sizeof(wchar_t));
        if (output == NULL || capacity < required) return required;
        ZeroMemory(output, size);
        result = waveOutMessage(
            (HWAVEOUT)(UINT_PTR)device_id,
            NW_DRV_QUERYFUNCTIONINSTANCEID,
            (DWORD_PTR)output,
            (DWORD_PTR)size
        );
        return result == MMSYSERR_NOERROR ? required : 0;
    }
}

uint32_t nw_waveout_default_endpoint_id(wchar_t* output, uint32_t capacity) {
    HRESULT coinit = CoInitializeEx(NULL, COINIT_APARTMENTTHREADED);
    IMMDeviceEnumerator* enumerator = NULL;
    IMMDevice* device = NULL;
    wchar_t* endpoint_id = NULL;
    uint32_t result = 0;

    if (FAILED(coinit) && coinit != RPC_E_CHANGED_MODE) return 0;
    if (FAILED(CoCreateInstance(
            &NW_CLSID_MMDeviceEnumerator,
            NULL,
            CLSCTX_INPROC_SERVER,
            &NW_IID_IMMDeviceEnumerator,
            (void**)&enumerator))) {
        goto cleanup;
    }
    if (FAILED(IMMDeviceEnumerator_GetDefaultAudioEndpoint(enumerator, eRender, eMultimedia, &device))) {
        goto cleanup;
    }
    if (FAILED(IMMDevice_GetId(device, &endpoint_id))) goto cleanup;
    result = copy_wide_string(endpoint_id, output, capacity);

cleanup:
    if (endpoint_id != NULL) CoTaskMemFree(endpoint_id);
    if (device != NULL) IMMDevice_Release(device);
    if (enumerator != NULL) IMMDeviceEnumerator_Release(enumerator);
    if (SUCCEEDED(coinit)) CoUninitialize();
    return result;
}

uint32_t nw_waveout_device_name(uint32_t device_id, wchar_t* output, uint32_t capacity) {
    WAVEOUTCAPSW caps;
    ZeroMemory(&caps, sizeof(caps));
    if (waveOutGetDevCapsW((UINT_PTR)device_id, &caps, (UINT)sizeof(caps)) != MMSYSERR_NOERROR) {
        return 0;
    }
    return copy_wide_string(caps.szPname, output, capacity);
}
