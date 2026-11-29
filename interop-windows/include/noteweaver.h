// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef NOTEWEAVER_ABI_H
#define NOTEWEAVER_ABI_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#ifndef NW_API
#if defined(_WIN32) && !defined(NOTEWEAVER_CINTEROP)
#define NW_API __declspec(dllimport)
#else
#define NW_API
#endif
#endif

#define NW_ABI_VERSION 1u
#define NW_OK 0
#define NW_ERROR -1
#define NW_INVALID_ARGUMENT -2

typedef struct NwSession NwSession;

typedef enum NwPlayState {
    NW_PLAY_IDLE = 0,
    NW_PLAY_PLAYING = 1,
    NW_PLAY_PAUSED = 2,
    NW_PLAY_STOPPED = 3,
    NW_PLAY_ERROR = 4
} NwPlayState;

typedef enum NwPlaybackMode {
    NW_MODE_SEQUENTIAL = 0,
    NW_MODE_SHUFFLE = 1,
    NW_MODE_REPEAT_ONE = 2,
    NW_MODE_SONG_LOOP = 3
} NwPlaybackMode;

typedef struct NwSnapshot {
    uint32_t struct_size;
    int32_t play_state;
    int32_t playback_mode;
    int32_t is_refreshing;
    int32_t is_loading;
    int32_t selected_index;
    int32_t loading_index;
    int32_t library_count;
    int32_t current_tick;
    int32_t total_ticks;
    int32_t sample_rate;
    int32_t decoded_samples;
    int32_t total_samples;
    int32_t resolved_samples;
    int32_t missing_samples;
    int32_t has_error;
    int32_t play_requested;
    int32_t loop_enabled;
    int64_t played_frames;
    int64_t duration_frames;
    int64_t natural_end_sequence;
    float volume;
    int32_t reserved;
} NwSnapshot;

typedef struct NwEffects {
    uint32_t struct_size;
    int32_t filter_enabled;
    float lowpass_hz;
    float highpass_hz;
    int32_t echo_enabled;
    float echo_delay_ms;
    float echo_feedback;
    float echo_wet;
    int32_t reverb_enabled;
    float reverb_room_size;
    float reverb_damping;
    float reverb_wet;
} NwEffects;

/* Paths and text are UTF-8. Commands are asynchronous; poll NwSnapshot for results. */
NW_API uint32_t nw_abi_version(void);
NW_API NwSession* nw_session_create(
    const char* game_home,
    const char* library_directory,
    char* error_buffer,
    int32_t error_capacity
);

/* Destroy must be serialized with every other call on the same handle. */
NW_API void nw_session_destroy(NwSession* session);
NW_API int32_t nw_set_game_home(NwSession* session, const char* game_home);
NW_API int32_t nw_refresh_library(NwSession* session);
/*
 * Replace the library with the given .nbs file paths (UTF-8 JSON string array,
 * order preserved). An empty array clears the library. Invalid entries are
 * skipped. Asynchronous; poll NwSnapshot.is_refreshing.
 */
NW_API int32_t nw_load_library_paths(NwSession* session, const char* paths_json,
                                     char* error_buffer, int32_t error_capacity);
NW_API int32_t nw_select_song(NwSession* session, int32_t index);
NW_API int32_t nw_play_pause(NwSession* session);
NW_API int32_t nw_play(NwSession* session);
NW_API int32_t nw_pause(NwSession* session);
NW_API int32_t nw_replay(NwSession* session);
NW_API int32_t nw_previous_song(NwSession* session);
NW_API int32_t nw_next_song(NwSession* session);
NW_API int32_t nw_seek_tick(NwSession* session, int32_t tick);
NW_API int32_t nw_set_playback_mode(NwSession* session, int32_t mode);
NW_API int32_t nw_set_volume(NwSession* session, float volume);
/* Empty device_id follows the system default; other values come from nw_copy_output_devices_json. */
NW_API int32_t nw_set_output_device(NwSession* session, const char* device_id);
NW_API int32_t nw_clear_error(NwSession* session);

/* struct_size must equal sizeof(NwSnapshot) or sizeof(NwEffects). */
NW_API int32_t nw_get_snapshot(NwSession* session, NwSnapshot* snapshot);
NW_API int32_t nw_get_effects(NwSession* session, NwEffects* effects);
NW_API int32_t nw_set_effects(NwSession* session, const NwEffects* effects);

/*
 * Copy functions return the required UTF-8 byte count, excluding the terminator.
 * Pass NULL/0 to query the size. If the buffer is too small, nothing is copied.
 */
NW_API int32_t nw_copy_library_title(NwSession* session, int32_t index, char* output, int32_t capacity);
NW_API int32_t nw_copy_library_author(NwSession* session, int32_t index, char* output, int32_t capacity);
NW_API int32_t nw_copy_library_path(NwSession* session, int32_t index, char* output, int32_t capacity);
/* Library entry chart specs; either output pointer may be NULL to skip. */
NW_API int32_t nw_library_entry_specs(
    NwSession* session,
    int32_t index,
    int32_t* length_ticks,
    float* tempo
);
NW_API int32_t nw_copy_selected_title(NwSession* session, char* output, int32_t capacity);
NW_API int32_t nw_copy_selected_author(NwSession* session, char* output, int32_t capacity);
/*
 * Copy the selected song's structure dump as UTF-8 JSON. Top-level keys:
 * title, author, originalAuthor, description, importedFrom, version,
 * lengthTicks, tempo, layerCount, tickFrames (integer array), events
 * (objects with f = frame, k = key, s = semitone offset, i = instrument).
 * Empty string when no song is selected. Size-query semantics as text functions.
 */
NW_API int32_t nw_copy_song_json(NwSession* session, char* output, int32_t capacity);
NW_API int32_t nw_copy_error(NwSession* session, char* output, int32_t capacity);
/* JSON array of {"id":"stable endpoint ID","name":"display name"} objects. */
NW_API int32_t nw_copy_output_devices_json(NwSession* session, char* output, int32_t capacity);

#ifdef __cplusplus
}
#endif

#endif
