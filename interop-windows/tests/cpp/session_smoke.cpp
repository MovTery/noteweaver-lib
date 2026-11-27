// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

#include <noteweaver.h>

#include <windows.h>

#include <chrono>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

namespace {

std::string toUtf8(const wchar_t* value) {
    if (value == nullptr || *value == L'\0') return {};
    const int size = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, value, -1, nullptr, 0, nullptr, nullptr);
    if (size <= 1) throw std::runtime_error("invalid UTF-16 argument");
    std::string result(static_cast<size_t>(size - 1), '\0');
    if (WideCharToMultiByte(
            CP_UTF8,
            WC_ERR_INVALID_CHARS,
            value,
            -1,
            result.data(),
            size,
            nullptr,
            nullptr) != size) {
        throw std::runtime_error("UTF-8 conversion failed");
    }
    return result;
}

void check(int32_t status, const char* operation) {
    if (status != NW_OK) throw std::runtime_error(std::string(operation) + " failed: " + std::to_string(status));
}

template <typename Copy>
std::string copyText(Copy copy) {
    const int32_t required = copy(nullptr, 0);
    if (required < 0) throw std::runtime_error("text size query failed: " + std::to_string(required));
    std::vector<char> output(static_cast<size_t>(required) + 1);
    const int32_t copied = copy(output.data(), required + 1);
    if (copied != required) {
        throw std::runtime_error("copy text failed: " + std::to_string(copied));
    }
    return std::string(output.data(), static_cast<size_t>(required));
}

std::string errorText(NwSession* session) {
    return copyText([session](char* output, int32_t capacity) {
        return nw_copy_error(session, output, capacity);
    });
}

NwSnapshot snapshot(NwSession* session) {
    NwSnapshot result{};
    result.struct_size = sizeof(NwSnapshot);
    check(nw_get_snapshot(session, &result), "get snapshot");
    return result;
}

} // namespace

int wmain(int argc, wchar_t** argv) {
    if (argc < 3 || argc > 4) {
        std::cerr << "usage: noteweaver-cpp-smoke <game-home> <library-dir> [play-ms]\n";
        return 2;
    }
    try {
        const std::string gameHome = toUtf8(argv[1]);
        const std::string library = toUtf8(argv[2]);
        const int playMs = argc == 4 ? std::stoi(toUtf8(argv[3])) : 1000;
        char createError[512]{};
        std::unique_ptr<NwSession, decltype(&nw_session_destroy)> session(
            nw_session_create(gameHome.c_str(), library.c_str(), createError, sizeof(createError)),
            &nw_session_destroy
        );
        if (!session) throw std::runtime_error("create failed: " + std::string(createError));
        if (nw_abi_version() != NW_ABI_VERSION) throw std::runtime_error("ABI version mismatch");

        check(nw_set_volume(session.get(), 0.0f), "set volume");
        check(nw_refresh_library(session.get()), "refresh library");
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(15);
        NwSnapshot state{};
        while (std::chrono::steady_clock::now() < deadline) {
            state = snapshot(session.get());
            if (!state.is_refreshing && state.library_count > 0) break;
            if (state.has_error) throw std::runtime_error("refresh failed: " + errorText(session.get()));
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
        }
        if (state.library_count <= 0) throw std::runtime_error("no NBS songs found");
        std::cout << "library=" << state.library_count << ", first="
                  << copyText([&](char* output, int32_t capacity) {
                         return nw_copy_library_title(session.get(), 0, output, capacity);
                     }) << '\n';

        check(nw_select_song(session.get(), 0), "select song");
        while (std::chrono::steady_clock::now() < deadline) {
            state = snapshot(session.get());
            if (state.selected_index == 0 && !state.is_loading && state.total_ticks > 0) break;
            if (state.has_error) throw std::runtime_error("load failed: " + errorText(session.get()));
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
        }
        if (state.selected_index != 0 || state.is_loading) throw std::runtime_error("song load timed out");
        std::this_thread::sleep_for(std::chrono::milliseconds(playMs));
        state = snapshot(session.get());
        std::cout << "state=" << state.play_state << ", tick=" << state.current_tick << '/' << state.total_ticks
                  << ", frames=" << state.played_frames << '/' << state.duration_frames
                  << ", decoded=" << state.decoded_samples << ", missing=" << state.missing_samples << '\n';
        check(nw_pause(session.get()), "pause");
        return state.played_frames > 0 ? 0 : 3;
    } catch (const std::exception& error) {
        std::cerr << "C++ smoke failed: " << error.what() << '\n';
        return 1;
    }
}
