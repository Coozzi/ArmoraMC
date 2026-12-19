const std = @import("std");
const builtin = @import("builtin");
const scalar = @import("scalar/palette.zig");
const vector = @import("neon/palette.zig");
const readout = @import("readout.zig");
const counter = @import("count.zig");
const neon = builtin.cpu.arch == .aarch64 and std.Target.aarch64.featureSetHas(builtin.cpu.features, .neon);

export fn mc_native_abi_version() u32 {
    return 1;
}

fn read4(comptime simd: bool, scratch: ?[*]u64, words: usize, out: ?[*]u32, size: usize) i32 {
    if (scratch == null or words != 256) return -1;
    if (out == null or size != 4096) return -2;
    var order: [16]u8 = undefined;
    const count = readout.read(simd, scratch.?[0..256], out.?[0..4096], &order);
    @memcpy(std.mem.asBytes(scratch.?[0..256])[0..count], order[0..count]);
    return count;
}

export fn mc_readout_palette4(scratch: ?[*]u64, words: usize, out: ?[*]u32, size: usize) i32 {
    return read4(neon, scratch, words, out, size);
}

export fn mc_readout_palette4_scalar(scratch: ?[*]u64, words: usize, out: ?[*]u32, size: usize) i32 {
    return read4(false, scratch, words, out, size);
}

fn grow4(comptime simd: bool, scratch: ?[*]u64, words: usize, out: ?[*]u64, size: usize) i32 {
    if (scratch == null or words != 256) return -1;
    if (out == null or size != 342) return -2;
    var indices: [4096]u32 = undefined;
    const count = read4(simd, scratch, words, &indices, indices.len);
    for (out.?[0..341], 0..) |*word, i| {
        var bits: u64 = 0;
        inline for (0..12) |j| bits |= @as(u64, indices[i * 12 + j]) << (5 * j);
        word.* = bits;
    }
    var tail: u64 = 0;
    inline for (0..4) |j| tail |= @as(u64, indices[4092 + j]) << (5 * j);
    out.?[341] = tail;
    return count;
}

export fn mc_grow_palette4(scratch: ?[*]u64, words: usize, out: ?[*]u64, size: usize) i32 {
    return grow4(neon, scratch, words, out, size);
}

export fn mc_grow_palette4_scalar(scratch: ?[*]u64, words: usize, out: ?[*]u64, size: usize) i32 {
    return grow4(false, scratch, words, out, size);
}

test "growth preserves first use, sparse IDs and 5-bit word padding" {
    var src: [256]u64 = undefined;
    var dst: [342]u64 = undefined;
    var prng = std.Random.DefaultPrng.init(0x439521);
    for (0..1000) |trial| {
        for (&src) |*word| word.* = switch (trial) {
            0 => 0xffffffffffffffff,
            1 => 0xeffffffeffffffff,
            2 => 0x0123456789abcdef,
            else => prng.random().int(u64),
        };
        if (trial == 1) src[255] = 0x0123ffffffffffff;
        var expected = [_]u64{0} ** 342;
        var order: [16]u8 = undefined;
        var n: usize = 0;
        for (0..4096) |i| {
            const id: u8 = @truncate((src[i / 16] >> @intCast((i % 16) * 4)) & 15);
            const mapped = std.mem.indexOfScalar(u8, order[0..n], id) orelse blk: {
                order[n] = id;
                n += 1;
                break :blk n - 1;
            };
            expected[i / 12] |= @as(u64, mapped) << @intCast((i % 12) * 5);
        }
        inline for (.{ mc_grow_palette4_scalar, mc_grow_palette4 }) |grow| {
            var scratch = src;
            @memset(&dst, ~@as(u64, 0));
            try std.testing.expectEqual(@as(i32, @intCast(n)), grow(&scratch, 256, &dst, 342));
            try std.testing.expectEqualSlices(u8, order[0..n], std.mem.asBytes(&scratch)[0..n]);
            try std.testing.expectEqualSlices(u64, &expected, &dst);
        }
    }
    try std.testing.expectEqual(@as(i32, -1), mc_grow_palette4(null, 256, &dst, 342));
    try std.testing.expectEqual(@as(i32, -1), mc_grow_palette4(&src, 255, &dst, 342));
    try std.testing.expectEqual(@as(i32, -2), mc_grow_palette4(&src, 256, null, 342));
    try std.testing.expectEqual(@as(i32, -2), mc_grow_palette4(&src, 256, &dst, 341));
}

fn checkedCount(
    comptime simd: bool,
    words: ?[*]const u64,
    word_count: usize,
    rt_mask: u32,
    counts: ?[*]u32,
    counts_len: usize,
    rt_coords: ?[*]u16,
    coords_cap: usize,
) i32 {
    if (words == null or word_count != 256) return -1;
    if (counts == null or counts_len != 16) return -2;
    if (rt_mask > 0xFFFF) return -3;
    if (rt_mask != 0 and (rt_coords == null or coords_cap != 4096)) return -2;
    if (simd and !neon) return -4;
    const written = counter.count(simd and neon, words.?[0..256], rt_mask, counts.?[0..16], rt_coords);
    return @intCast(written);
}

export fn mc_count_palette4(
    words: ?[*]const u64,
    word_count: usize,
    rt_mask: u32,
    counts: ?[*]u32,
    counts_len: usize,
    rt_coords: ?[*]u16,
    coords_cap: usize,
) i32 {
    return checkedCount(neon, words, word_count, rt_mask, counts, counts_len, rt_coords, coords_cap);
}

export fn mc_count_palette4_scalar(
    words: ?[*]const u64,
    word_count: usize,
    rt_mask: u32,
    counts: ?[*]u32,
    counts_len: usize,
    rt_coords: ?[*]u16,
    coords_cap: usize,
) i32 {
    return checkedCount(false, words, word_count, rt_mask, counts, counts_len, rt_coords, coords_cap);
}

export fn mc_count_palette4_neon(
    words: ?[*]const u64,
    word_count: usize,
    rt_mask: u32,
    counts: ?[*]u32,
    counts_len: usize,
    rt_coords: ?[*]u16,
    coords_cap: usize,
) i32 {
    return checkedCount(true, words, word_count, rt_mask, counts, counts_len, rt_coords, coords_cap);
}

fn checked(comptime simd: bool, in: ?[*]const u32, n: usize, out: ?[*]u64, m: usize) i32 {
    if (in == null or n != 4096) return -1;
    if (out == null or m != 256) return -2;
    if (simd and !neon) return -4;
    const pack = if (simd) vector.pack else scalar.pack;
    return pack(in.?[0..4096], out.?[0..256]);
}

export fn mc_pack_palette4(in: ?[*]const u32, n: usize, out: ?[*]u64, m: usize) i32 {
    return checked(neon, in, n, out, m);
}
export fn mc_pack_palette4_neon(in: ?[*]const u32, n: usize, out: ?[*]u64, m: usize) i32 {
    return checked(true, in, n, out, m);
}
export fn mc_pack_palette4_scalar(in: ?[*]const u32, n: usize, out: ?[*]u64, m: usize) i32 {
    return checked(false, in, n, out, m);
}

export fn mc_pack_palette4_batch(in: ?[*]const u32, n: usize, out: ?[*]u64, m: usize) i32 {
    if (in == null or n < 4096 or n > 16 * 4096 or n % 4096 != 0) return -1;
    const sections = n / 4096;
    if (out == null or m != sections * 256) return -2;
    const pack = if (neon) vector.pack else scalar.pack;
    for (0..sections) |section| {
        const start = section * 4096;
        const status = pack(in.?[start..][0..4096], out.?[section * 256 ..][0..256]);
        if (status != 0) return status;
    }
    return 0;
}

test "abi, bounds, word order and out of range" {
    var input: [4096]u32 = undefined;
    var out: [256]u64 = undefined;
    for (&input, 0..) |*v, i| v.* = @intCast(i % 16);
    const eq = std.testing.expectEqual;
    try eq(1, mc_native_abi_version());
    try eq(-1, mc_pack_palette4(null, 4096, &out, 256));
    try eq(-1, mc_pack_palette4(&input, 4095, &out, 256));
    try eq(-2, mc_pack_palette4(&input, 4096, &out, 255));
    try eq(-2, mc_pack_palette4(&input, 4096, null, 256));
    try eq(0, mc_pack_palette4(&input, 4096, &out, 256));
    try eq(@as(u64, 0xfedcba9876543210), out[0]);
    try eq(if (neon) @as(i32, 0) else -4, mc_pack_palette4_neon(&input, 4096, &out, 256));
    for ([_]u32{ 16, 256, 0xffffffff }) |bad| {
        input[4095] = bad;
        try eq(-3, scalar.pack(&input, &out));
        try eq(-3, vector.pack(&input, &out));
    }
}

test "10000 seeded batches and round trips" {
    var prng = std.Random.DefaultPrng.init(2662);
    var input: [4096]u32 = undefined;
    var reference: [256]u64 = undefined;
    var actual: [256]u64 = undefined;
    for (0..10002) |i| {
        for (&input) |*v| v.* = if (i == 0) 0 else if (i == 1) 15 else prng.random().int(u4);
        try std.testing.expectEqual(0, scalar.pack(&input, &reference));
        try std.testing.expectEqual(0, vector.pack(&input, &actual));
        try std.testing.expectEqualSlices(u64, &reference, &actual);
        for (input, 0..) |v, j| try std.testing.expectEqual(v, @as(u32, @intCast((actual[j / 16] >> @intCast((j % 16) * 4)) & 15)));
    }
}

test "palette readout preserves first appearance, including last nibble" {
    var prng = std.Random.DefaultPrng.init(2662);
    var input: [4096]u32 = undefined;
    var raw: [256]u64 = undefined;
    var actual: [4096]u32 = undefined;
    const eq = std.testing.expectEqual;
    try eq(-1, mc_readout_palette4(null, 256, &actual, 4096));
    try eq(-1, mc_readout_palette4(&raw, 255, &actual, 4096));
    try eq(-2, mc_readout_palette4(&raw, 256, null, 4096));
    try eq(-2, mc_readout_palette4(&raw, 256, &actual, 4095));
    for (0..10003) |round| {
        const limit: u32 = @intCast(1 + round % 16);
        var order: [16]u8 = undefined;
        var seen = [_]u32{16} ** 16;
        var count: u8 = 0;
        for (&input, 0..) |*v, j| {
            const id: u8 = switch (round) {
                0 => 15,
                1 => if (j == 4095) 15 else 7,
                2 => @intCast(15 - (j / 256)),
                3 => if (j < 16) 5 else if (j < 32) @intCast(j & 15) else 5,
                4 => if (j < 4080) 0 else 1,
                else => @intCast(prng.random().int(u32) % limit),
            };
            if (seen[id] == 16) {
                order[count] = id;
                seen[id] = count;
                count += 1;
            }
            v.* = id;
        }
        try eq(0, scalar.pack(&input, &raw));
        try eq(@as(i32, count), mc_readout_palette4(&raw, 256, &actual, 4096));
        try std.testing.expectEqualSlices(u8, order[0..count], std.mem.asBytes(&raw)[0..count]);
        for (input, actual) |id, mapped| try eq(seen[id], mapped);
    }
}

test "batch section bounds, distinct sections and invalid last section" {
    var input: [16 * 4096]u32 = undefined;
    var output: [16 * 256]u64 = undefined;
    const eq = std.testing.expectEqual;
    try eq(-1, mc_pack_palette4_batch(null, 4096, &output, 256));
    try eq(-1, mc_pack_palette4_batch(&input, 0, &output, 0));
    try eq(-1, mc_pack_palette4_batch(&input, 4095, &output, 256));
    try eq(-1, mc_pack_palette4_batch(&input, 17 * 4096, &output, 17 * 256));
    try eq(-2, mc_pack_palette4_batch(&input, 4096, null, 256));
    try eq(-2, mc_pack_palette4_batch(&input, 4096, &output, 257));

    for (0..16) |section| {
        for (input[section * 4096 ..][0..4096]) |*value| value.* = @intCast(section % 16);
    }
    try eq(0, mc_pack_palette4_batch(&input, input.len, &output, output.len));
    for (0..16) |section| {
        const nibble: u64 = @intCast(section % 16);
        try eq(nibble * 0x1111111111111111, output[section * 256]);
    }

    input[15 * 4096 + 4095] = 16;
    try eq(-3, mc_pack_palette4_batch(&input, input.len, &output, output.len));
}

fn refCount4(words: *const [256]u64, rt_mask: u32, counts: *[16]u32, coords: *[4096]u16) u32 {
    counts.* = [_]u32{0} ** 16;
    var n: u32 = 0;
    for (words, 0..) |w, wi| {
        for (0..16) |j| {
            const id: u5 = @intCast((w >> @intCast(j * 4)) & 15);
            counts[id] += 1;
            if (((rt_mask >> id) & 1) != 0) {
                coords[n] = (@as(u16, id) << 12) | @as(u16, @intCast(wi * 16 + j));
                n += 1;
            }
        }
    }
    return n;
}

test "count4 abi errors, boundaries and 10000 seeded round trips" {
    const eq = std.testing.expectEqual;
    var words = [_]u64{0} ** 256;
    var ref_counts: [16]u32 = undefined;
    var s_counts: [16]u32 = undefined;
    var v_counts: [16]u32 = undefined;
    var ref_coords: [4096]u16 = undefined;
    var s_coords: [4096]u16 = undefined;
    var v_coords: [4096]u16 = undefined;

    // Validation order and error codes
    try eq(-1, mc_count_palette4(null, 256, 0, &s_counts, 16, null, 0));
    try eq(-1, mc_count_palette4(&words, 255, 0, &s_counts, 16, null, 0));
    try eq(-2, mc_count_palette4(&words, 256, 0, null, 16, null, 0));
    try eq(-2, mc_count_palette4(&words, 256, 0, &s_counts, 15, null, 0));
    try eq(-3, mc_count_palette4(&words, 256, 0x10000, &s_counts, 16, &s_coords, 4096));
    try eq(-2, mc_count_palette4(&words, 256, 1, &s_counts, 16, null, 4096));
    try eq(-2, mc_count_palette4(&words, 256, 1, &s_counts, 16, &s_coords, 4095));
    try eq(0, mc_count_palette4(&words, 256, 0, &s_counts, 16, null, 0));
    try eq(if (neon) @as(i32, 0) else -4, mc_count_palette4_neon(&words, 256, 0, &v_counts, 16, null, 0));

    // Boundary shapes: all-0, all-15, single non-uniform word, 255 non-uniform words,
    // 256 almost-uniform words (u8 overflow check), RT only at voxel 4095, rt_mask=0xFFFF.
    const cases = 8;
    for (0..cases) |c| {
        var rt_mask: u32 = 0;
        switch (c) {
            0 => {
                words = [_]u64{0} ** 256;
                rt_mask = 0;
            },
            1 => {
                words = [_]u64{0xFFFFFFFFFFFFFFFF} ** 256;
                rt_mask = 1 << 15;
            },
            2 => {
                words = [_]u64{0} ** 256;
                words[13] = 0x123456789ABCDEF0;
                rt_mask = 0;
            },
            3 => {
                words = [_]u64{0x0123456789ABCDEF} ** 256;
                words[0] = 0;
                rt_mask = 0;
            },
            4 => {
                words = [_]u64{0x0000000000000001} ** 256;
                rt_mask = 0;
            },
            5 => {
                words = [_]u64{0x0000000000000001} ** 256;
                rt_mask = 0x0003;
            },
            6 => {
                words = [_]u64{0} ** 256;
                words[255] = @as(u64, 9) << 60;
                rt_mask = 1 << 9;
            },
            else => {
                words = [_]u64{0xFEDCBA9876543210} ** 256;
                rt_mask = 0xFFFF;
            },
        }
        const rn = refCount4(&words, rt_mask, &ref_counts, &ref_coords);
        const sn = mc_count_palette4_scalar(&words, 256, rt_mask, &s_counts, 16, if (rt_mask == 0) null else &s_coords, if (rt_mask == 0) 0 else 4096);
        const vn = mc_count_palette4(&words, 256, rt_mask, &v_counts, 16, if (rt_mask == 0) null else &v_coords, if (rt_mask == 0) 0 else 4096);
        try eq(@as(i32, @intCast(rn)), sn);
        try eq(@as(i32, @intCast(rn)), vn);
        try std.testing.expectEqualSlices(u32, &ref_counts, &s_counts);
        try std.testing.expectEqualSlices(u32, &ref_counts, &v_counts);
        if (rt_mask != 0) {
            try std.testing.expectEqualSlices(u16, ref_coords[0..rn], s_coords[0..rn]);
            try std.testing.expectEqualSlices(u16, ref_coords[0..rn], v_coords[0..rn]);
        }
    }

    var prng = std.Random.DefaultPrng.init(2662);
    const rng = prng.random();
    for (0..10000) |round| {
        const dense = (round & 3) != 0;
        const limit: u32 = @intCast(1 + (round % 16));
        for (&words, 0..) |*w, wi| {
            if (!dense and (rng.int(u8) < 110)) {
                const id: u64 = rng.int(u32) % limit;
                w.* = id * 0x1111111111111111;
            } else if (limit == 16) {
                w.* = rng.int(u64);
            } else {
                var val: u64 = 0;
                for (0..16) |j| {
                    val |= (@as(u64, rng.int(u32) % limit)) << @intCast(j * 4);
                }
                w.* = val;
            }
            _ = wi;
        }
        const rt_mask: u32 = if ((round & 1) == 0) 0 else (rng.int(u16));
        const rn = refCount4(&words, rt_mask, &ref_counts, &ref_coords);
        const sn = mc_count_palette4_scalar(&words, 256, rt_mask, &s_counts, 16, if (rt_mask == 0) null else &s_coords, if (rt_mask == 0) 0 else 4096);
        const vn = mc_count_palette4(&words, 256, rt_mask, &v_counts, 16, if (rt_mask == 0) null else &v_coords, if (rt_mask == 0) 0 else 4096);
        try eq(@as(i32, @intCast(rn)), sn);
        try eq(@as(i32, @intCast(rn)), vn);
        try std.testing.expectEqualSlices(u32, &ref_counts, &s_counts);
        try std.testing.expectEqualSlices(u32, &ref_counts, &v_counts);
        if (rt_mask != 0) {
            try std.testing.expectEqualSlices(u16, ref_coords[0..rn], s_coords[0..rn]);
            try std.testing.expectEqualSlices(u16, ref_coords[0..rn], v_coords[0..rn]);
        }
    }
}
