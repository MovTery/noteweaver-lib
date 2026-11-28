// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

#include <chrono>
#include <cstdint>
#include <iostream>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
#include <windows.h>
#include "noteweaver.h"

namespace {
struct SessionGuard {
    NwSession* value = nullptr;
    ~SessionGuard() {
        if (value) nw_session_destroy(value);
    }
};

bool succeeded(int32_t status, const char* operation) {
    if (status == NW_OK) return true;
    std::cerr << operation << " failed with status " << status << '\n';
    return false;
}

std::string copyIndexed(
    NwSession* session,
    int32_t index,
    int32_t (*copy)(NwSession*, int32_t, char*, int32_t)
) {
    const int32_t required = copy(session, index, nullptr, 0);
    if (required < 0) throw std::runtime_error("Native string size query failed");
    std::vector<char> output(static_cast<size_t>(required) + 1);
    const int32_t copied = copy(session, index, output.data(), static_cast<int32_t>(output.size()));
    if (copied < 0 || copied > required) throw std::runtime_error("Native string copy failed");
    return std::string(output.data(), static_cast<size_t>(copied));
}

std::string toUtf8(const wchar_t* value) {
    const int required = WideCharToMultiByte(
        CP_UTF8, WC_ERR_INVALID_CHARS, value, -1, nullptr, 0, nullptr, nullptr
    );
    if (required <= 0) throw std::runtime_error("Unable to convert argument to UTF-8");
    std::vector<char> output(static_cast<size_t>(required));
    const int written = WideCharToMultiByte(
        CP_UTF8, WC_ERR_INVALID_CHARS, value, -1, output.data(), required, nullptr, nullptr
    );
    if (written != required) throw std::runtime_error("Unable to convert argument to UTF-8");
    return std::string(output.data(), output.size() - 1);
}
}

int wmain(int argc, wchar_t** argv) {
    if (argc != 2) {
        std::cerr << "Usage: noteweaver-library-scan-smoke <library-directory>\n";
        return 2;
    }
    char error[4096] = {};
    const std::string libraryDirectory = toUtf8(argv[1]);
    SessionGuard session{nw_session_create("", libraryDirectory.c_str(), error, sizeof(error))};
    if (!session.value) {
        std::cerr << "nw_session_create failed: " << error << '\n';
        return 1;
    }
    if (!succeeded(nw_refresh_library(session.value), "nw_refresh_library")) return 1;

    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(10);
    NwSnapshot snapshot{};
    snapshot.struct_size = sizeof(snapshot);
    while (true) {
        if (!succeeded(nw_get_snapshot(session.value, &snapshot), "nw_get_snapshot")) return 1;
        if (snapshot.is_refreshing == 0) break;
        if (std::chrono::steady_clock::now() >= deadline) {
            std::cerr << "Library refresh timed out\n";
            return 1;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    if (snapshot.has_error != 0 || snapshot.library_count != 1) {
        std::cerr << "Unexpected scan result: count=" << snapshot.library_count
                  << ", error=" << snapshot.has_error << '\n';
        return 1;
    }

    int32_t lengthTicks = 0;
    float tempo = 0;
    if (!succeeded(
        nw_library_entry_specs(session.value, 0, &lengthTicks, &tempo),
        "nw_library_entry_specs"
    )) return 1;
    const std::string title = copyIndexed(session.value, 0, nw_copy_library_title);
    if (title != "Note Weaver Smoke" || lengthTicks != 1 || tempo != 5.0f) {
        std::cerr << "Fixture metadata mismatch\n";
        return 1;
    }
    std::cout << "Verified native library scan: title=" << title
              << ", lengthTicks=" << lengthTicks << ", tempo=" << tempo << '\n';
    return 0;
}
