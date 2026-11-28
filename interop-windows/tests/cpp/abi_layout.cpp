// SPDX-FileCopyrightText: Copyright (C) 2026 MovTery and contributors
// SPDX-License-Identifier: GPL-3.0-or-later

#include <cstddef>
#include <iostream>
#include "noteweaver.h"

int main() {
    std::cout
        << "{\"snapshotSize\":" << sizeof(NwSnapshot)
        << ",\"effectsSize\":" << sizeof(NwEffects)
        << ",\"snapshotOffsets\":{"
        << "\"played_frames\":" << offsetof(NwSnapshot, played_frames)
        << ",\"duration_frames\":" << offsetof(NwSnapshot, duration_frames)
        << ",\"natural_end_sequence\":" << offsetof(NwSnapshot, natural_end_sequence)
        << ",\"volume\":" << offsetof(NwSnapshot, volume)
        << ",\"reserved\":" << offsetof(NwSnapshot, reserved)
        << "}}\n";
    return 0;
}
