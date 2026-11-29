"""Read the small Android 15 Winscope wire subset needed for evidence checks.

Field numbers are checked against the AOSP android-15.0.0_r36 schemas by the
static contract suite. This is a completeness check, not a trace viewer.
"""

import hashlib
import mmap
from collections import defaultdict

NS = 1_000_000_000
CLOCK_TOLERANCE = 25_000_000
SOURCES = (
    "android.windowmanager",
    "android.surfaceflinger.layers",
    "android.surfaceflinger.transactions",
    "com.android.wm.shell.transition",
)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def varint(data, index, end):
    value = 0
    for bit in range(0, 70, 7):
        if index >= end:
            raise ValueError("Truncated protobuf varint")
        byte = data[index]
        index += 1
        value |= (byte & 127) << bit
        if byte < 128:
            if value >= 1 << 64:
                raise ValueError("Oversized protobuf varint")
            return value, index
    raise ValueError("Oversized protobuf varint")


def fields(data):
    end = len(data)
    index = 0
    while index < end:
        tag, index = varint(data, index, end)
        number, wire = divmod(tag, 8)
        if not 0 < number < 1 << 29:
            raise ValueError("Invalid protobuf tag")
        if wire == 0:
            value, index = varint(data, index, end)
        elif wire in (1, 2, 5):
            if wire == 2:
                size, index = varint(data, index, end)
            else:
                size = {1: 8, 5: 4}[wire]
            stop = index + size
            if stop > end:
                raise ValueError("Truncated protobuf payload")
            value = data[index:stop]
            if wire != 2:
                value = int.from_bytes(value, "little")
            index = stop
        else:
            raise ValueError("Unsupported protobuf wire type")
        yield number, value


def epoch_ns(value):
    seconds, separator, fraction = value.partition(".")
    if not seconds.isdecimal() or not separator or not 1 <= len(fraction) <= 9 or not fraction.isdecimal():
        raise ValueError("Invalid guest epoch timestamp")
    return int(seconds) * NS + int(fraction.ljust(9, "0"))


def clock_snapshot(payload):
    clocks = {}
    for number, clock in fields(payload):
        if number != 1:
            continue
        properties = dict(fields(clock))
        if properties.get(1) in (1, 6) and not properties.get(3):
            clocks[properties[1]] = properties[2] * properties.get(4, 1)
    if 1 in clocks and 6 in clocks:
        return clocks[6], clocks[1] - clocks[6]
    return None


def layer_snapshot(payload, target_tokens):
    snapshot = dict(fields(payload))
    matching_layers = []
    for number, layer in fields(snapshot.get(3, b"")):
        if number != 1:
            continue
        properties = dict(fields(layer))
        name = properties.get(2, b"")
        layer_id = properties.get(1, 0)
        if not layer_id or b"ActivityRecordInputSink" in name or not all(token in name for token in target_tokens):
            continue
        input_info = dict(fields(properties.get(47, b"")))
        color = dict(fields(properties.get(20, b"")))
        if input_info.keys() & {3, 6, 8, 17} and 4 in color:
            matching_layers.append((snapshot.get(1, 0), layer_id))
    return snapshot.get(1, 0), bool(snapshot.get(6)), matching_layers


def inspect_trace(path, start_epoch, end_epoch, target_tokens, duration_ms, *, target_interval=None):
    """Gate a single-guest trace on completeness and BOOTTIME/epoch coverage."""
    if not 0 < path.stat().st_size <= 128 * 1024 * 1024:
        raise ValueError("Empty or oversized trace")
    starts, stops, offsets, problems, target = [], [], [], [], []
    timestamps = defaultdict(list)
    seen_seq = set()
    stats_count = 0
    config_count = 0
    with path.open("rb") as stream, mmap.mmap(stream.fileno(), 0, access=mmap.ACCESS_READ) as data:
        for number, payload in fields(data):
            if number != 1 or not isinstance(payload, bytes):
                raise ValueError("Unexpected field in Perfetto Trace")
            packet_fields = list(fields(payload))
            packet = dict(packet_fields)
            # Android 15 moved legacy raw input (106) into Winscope extension 5.
            # Only the WindowManager extension is authorized in this capture.
            if any(number == 106 or (number == 112 and any(key != 6 for key, _ in fields(value)))
                   for number, value in packet_fields):
                problems.append("unexpected Winscope extension or raw input event")
            if 50 in packet:
                raise ValueError("Compressed packets are outside the configuration")
            if 33 in packet:
                config_count += 1
                config = list(fields(packet[33]))
                data_sources = [
                    dict(fields(dict(fields(value))[1]))[1].decode()
                    for field, value in config if field == 2
                ]
                if tuple(data_sources) != SOURCES or dict(config).get(3) != duration_ms:
                    problems.append("embedded Perfetto config differs from the requested trace")
            clock_id = packet.get(58, 6)
            sequence = packet.get(10)
            first = sequence not in seen_seq
            if sequence is not None:
                seen_seq.add(sequence)
            if packet.get(42) and not first:
                problems.append("packet loss on a previously seen sequence")
            if 6 in packet and (snapshot := clock_snapshot(packet[6])):
                offsets.append(snapshot)
            if 69 in packet:
                events = dict(fields(packet[69]))
                if (events.get(1) or events.get(5)) and (clock_id != 6 or not packet.get(8)):
                    problems.append("service lifecycle clock is unknown")
                if events.get(1):
                    starts.append(packet.get(8, 0))
                if events.get(5):
                    stops.append(packet.get(8, 0))
                if any(events.get(field) for field in (6, 7, 8)):
                    problems.append("Perfetto service reported an incomplete session")
            if 35 in packet:
                buffers = []
                for field, value in fields(packet[35]):
                    if field == 1:
                        buffers.append(dict(fields(value)))
                    if (field in (8, 9, 10, 14) and value) or (field == 15 and value == 2):
                        problems.append("Perfetto trace stats report loss or failed flush")
                if buffers:
                    stats_count += 1
                if any(any(buffer.get(flag) for flag in (3, 6, 9, 18, 19)) for buffer in buffers):
                    problems.append("Perfetto buffer overwrite, discard, corruption or writer loss")
            if 112 in packet:
                extension = dict(fields(packet[112]))
                if 6 in extension:
                    wm = dict(fields(extension[6]))
                    if wm.get(3):
                        timestamps[SOURCES[0]].append(wm.get(1, 0))
            if 93 in packet:
                ts, missed, matches = layer_snapshot(packet[93], target_tokens)
                timestamps[SOURCES[1]].append(ts)
                target.extend(matches)
                if missed:
                    problems.append("SurfaceFlinger missed layer entries")
            if 94 in packet:
                transaction = dict(fields(packet[94]))
                timestamps[SOURCES[2]].append(transaction.get(1, 0))
            if 96 in packet:
                transition = dict(fields(packet[96]))
                if transition.get(1):
                    timestamps[SOURCES[3]].extend(transition.get(field, 0) for field in range(2, 10))

    if len(starts) != 1 or len(stops) != 1 or not stats_count or config_count != 1:
        problems.append("trace config, service start, stop or buffer stats missing")
    offsets.sort()
    if len(offsets) < 2 or offsets[-1][0] == offsets[0][0]:
        problems.append("need two BOOTTIME/REALTIME clock snapshots")
    target_counts = dict.fromkeys(SOURCES, 0)
    target_layers = []
    if offsets and starts and stops:
        deltas = [delta for _, delta in offsets]
        earliest_start = start_epoch - max(deltas)
        latest_end = end_epoch - min(deltas)
        phase_start, phase_end = target_interval or (start_epoch, end_epoch)
        latest_start = phase_start - min(deltas)
        earliest_end = phase_end - max(deltas)
        if max(deltas) - min(deltas) > CLOCK_TOLERANCE:
            problems.append("guest wall clock stepped or drifted")
        if (not start_epoch <= phase_start < phase_end <= end_epoch or latest_start > earliest_end
                or starts[0] + CLOCK_TOLERANCE > earliest_start
                or stops[0] - CLOCK_TOLERANCE < latest_end):
            problems.append("trace does not bracket the requested guest interval")
        target_counts = {
            name: sum(latest_start <= ts <= earliest_end for ts in timestamps[name])
            for name in SOURCES
        }
        target_layers = [layer_id for ts, layer_id in target if latest_start <= ts <= earliest_end]
        if not all(target_counts.values()):
            problems.append("one or more Winscope streams have no payload in the target launch/readiness phase")
        if not target_layers:
            problems.append("target layer alpha/input-window metadata missing from the target phase")

    return {
        "valid": not problems,
        "problems": sorted(set(problems)),
        "bytes": path.stat().st_size,
        "sha256": digest(path),
        "source_events_in_target_phase": target_counts,
        "target_input_layer_samples": len(target_layers),
        "target_input_layer_ids": sorted(set(target_layers)),
        "clock_offsets_ns": [delta for _, delta in offsets],
        "all_sources_started_ns": starts,
        "trace_stopped_ns": stops,
        "guest_epoch_interval_ns": [start_epoch, end_epoch],
        "guest_epoch_target_phase_ns": list(target_interval or (start_epoch, end_epoch)),
    }
