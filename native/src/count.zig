const std = @import("std");

const Bytes = @Vector(16, u8);
const UNIFORM_MULT: u64 = 0x1111111111111111;

fn lookup(ids: Bytes, table: Bytes) Bytes {
    return asm ("tbl %[result].16b, { %[table].16b }, %[ids].16b"
        : [result] "=w" (-> Bytes),
        : [table] "w" (table),
          [ids] "w" (ids),
    );
}

inline fn emitUniformRt(base: u16, id: u8, rt_coords: [*]u16, out_len: *u32) void {
    const tag: u16 = @as(u16, id) << 12;
    const n = out_len.*;
    inline for (0..16) |j| {
        rt_coords[n + j] = tag | (base + @as(u16, @intCast(j)));
    }
    out_len.* = n + 16;
}

inline fn emitWordRt(word: u64, base: u16, rt_mask: u32, rt_coords: [*]u16, out_len: *u32) void {
    var v = word;
    var n = out_len.*;
    inline for (0..16) |j| {
        const id: u5 = @intCast(v & 15);
        v >>= 4;
        if (((rt_mask >> id) & 1) != 0) {
            rt_coords[n] = (@as(u16, id) << 12) | (base + @as(u16, @intCast(j)));
            n += 1;
        }
    }
    out_len.* = n;
}

inline fn accumulateBytesNeon(bytes: Bytes, acc: *[16]Bytes) void {
    const ones: Bytes = @splat(1);
    const zeros: Bytes = @splat(0);
    const lo = bytes & @as(Bytes, @splat(15));
    const hi = bytes >> @splat(4);
    inline for (0..16) |k| {
        const kv: Bytes = @splat(@intCast(k));
        const m_lo: Bytes = @select(u8, lo == kv, ones, zeros);
        const m_hi: Bytes = @select(u8, hi == kv, ones, zeros);
        acc[k] += m_lo + m_hi;
    }
}

inline fn flushNeon(acc: *[16]Bytes, counts: *[16]u32) void {
    inline for (0..16) |k| {
        counts[k] += @reduce(.Add, @as(@Vector(16, u16), acc[k]));
        acc[k] = @splat(0);
    }
}

fn countScalar(
    comptime with_rt: bool,
    words: *const [256]u64,
    rt_mask: u32,
    counts: *[16]u32,
    rt_coords: ?[*]u16,
) u32 {
    var c0 = [_]u32{0} ** 16;
    var c1 = [_]u32{0} ** 16;
    var c2 = [_]u32{0} ** 16;
    var c3 = [_]u32{0} ** 16;
    var out_len: u32 = 0;

    for (words, 0..) |w, wi| {
        const first: usize = @intCast(w & 15);
        if (w == @as(u64, first) * UNIFORM_MULT) {
            c0[first] += 16;
            if (with_rt and ((rt_mask >> @as(u5, @intCast(first))) & 1) != 0) {
                emitUniformRt(@intCast(wi * 16), @intCast(first), rt_coords.?, &out_len);
            }
            continue;
        }
        if (with_rt) {
            var v = w;
            const base: u16 = @intCast(wi * 16);
            inline for (0..4) |g| {
                const id0: usize = @intCast(v & 15);
                const id1: usize = @intCast((v >> 4) & 15);
                const id2: usize = @intCast((v >> 8) & 15);
                const id3: usize = @intCast((v >> 12) & 15);
                c0[id0] += 1;
                c1[id1] += 1;
                c2[id2] += 1;
                c3[id3] += 1;
                if (((rt_mask >> @as(u5, @intCast(id0))) & 1) != 0) {
                    rt_coords.?[out_len] = (@as(u16, @intCast(id0)) << 12) | (base + @as(u16, @intCast(g * 4 + 0)));
                    out_len += 1;
                }
                if (((rt_mask >> @as(u5, @intCast(id1))) & 1) != 0) {
                    rt_coords.?[out_len] = (@as(u16, @intCast(id1)) << 12) | (base + @as(u16, @intCast(g * 4 + 1)));
                    out_len += 1;
                }
                if (((rt_mask >> @as(u5, @intCast(id2))) & 1) != 0) {
                    rt_coords.?[out_len] = (@as(u16, @intCast(id2)) << 12) | (base + @as(u16, @intCast(g * 4 + 2)));
                    out_len += 1;
                }
                if (((rt_mask >> @as(u5, @intCast(id3))) & 1) != 0) {
                    rt_coords.?[out_len] = (@as(u16, @intCast(id3)) << 12) | (base + @as(u16, @intCast(g * 4 + 3)));
                    out_len += 1;
                }
                v >>= 16;
            }
        } else {
            var v = w;
            inline for (0..4) |_| {
                c0[@intCast(v & 15)] += 1;
                c1[@intCast((v >> 4) & 15)] += 1;
                c2[@intCast((v >> 8) & 15)] += 1;
                c3[@intCast((v >> 12) & 15)] += 1;
                v >>= 16;
            }
        }
    }

    inline for (0..16) |k| {
        counts[k] = c0[k] + c1[k] + c2[k] + c3[k];
    }
    return out_len;
}

fn countNeon(
    comptime with_rt: bool,
    words: *const [256]u64,
    rt_mask: u32,
    counts: *[16]u32,
    rt_coords: ?[*]u16,
) u32 {
    counts.* = [_]u32{0} ** 16;
    var acc = [_]Bytes{@splat(0)} ** 16;

    if (!with_rt) {
        var non_unif: [256]u64 = undefined;
        var nu_len: usize = 0;
        for (words) |w| {
            const first: usize = @intCast(w & 15);
            if (w == @as(u64, first) * UNIFORM_MULT) {
                counts[first] += 16;
            } else {
                non_unif[nu_len] = w;
                nu_len += 1;
            }
        }
        const pairs = nu_len / 2;
        const first_half = @min(pairs, 64);
        var p: usize = 0;
        while (p < first_half) : (p += 1) {
            const pair_words = [2]u64{ non_unif[p * 2], non_unif[p * 2 + 1] };
            accumulateBytesNeon(@bitCast(pair_words), &acc);
        }
        if (first_half > 0) flushNeon(&acc, counts);
        while (p < pairs) : (p += 1) {
            const pair_words = [2]u64{ non_unif[p * 2], non_unif[p * 2 + 1] };
            accumulateBytesNeon(@bitCast(pair_words), &acc);
        }
        if (pairs > first_half) flushNeon(&acc, counts);
        if ((nu_len & 1) != 0) {
            var v = non_unif[nu_len - 1];
            inline for (0..16) |_| {
                counts[@intCast(v & 15)] += 1;
                v >>= 4;
            }
        }
        return 0;
    }

    var rt_lut_arr: [16]u8 = undefined;
    inline for (0..16) |k| {
        rt_lut_arr[k] = if (((rt_mask >> @as(u5, @intCast(k))) & 1) != 0) 1 else 0;
    }
    const rt_lut: Bytes = rt_lut_arr;
    const out_ptr = rt_coords.?;
    var out_len: u32 = 0;
    var active_in_half = false;

    for (0..128) |pair| {
        const w0 = words[pair * 2];
        const w1 = words[pair * 2 + 1];
        const f0: usize = @intCast(w0 & 15);
        const f1: usize = @intCast(w1 & 15);
        const unif0 = w0 == @as(u64, f0) * UNIFORM_MULT;
        const unif1 = w1 == @as(u64, f1) * UNIFORM_MULT;

        if (unif0 and unif1) {
            counts[f0] += 16;
            if (((rt_mask >> @as(u5, @intCast(f0))) & 1) != 0) {
                emitUniformRt(@intCast(pair * 32), @intCast(f0), out_ptr, &out_len);
            }
            counts[f1] += 16;
            if (((rt_mask >> @as(u5, @intCast(f1))) & 1) != 0) {
                emitUniformRt(@intCast(pair * 32 + 16), @intCast(f1), out_ptr, &out_len);
            }
        } else {
            const pair_words = [2]u64{ w0, w1 };
            const bytes: Bytes = @bitCast(pair_words);
            accumulateBytesNeon(bytes, &acc);
            active_in_half = true;

            const lo = bytes & @as(Bytes, @splat(15));
            const hi = bytes >> @splat(4);
            const hit = lookup(lo, rt_lut) | lookup(hi, rt_lut);
            if (@reduce(.Or, hit) != 0) {
                emitWordRt(w0, @intCast(pair * 32), rt_mask, out_ptr, &out_len);
                emitWordRt(w1, @intCast(pair * 32 + 16), rt_mask, out_ptr, &out_len);
            }
        }

        if (pair == 63 or pair == 127) {
            if (active_in_half) {
                flushNeon(&acc, counts);
                active_in_half = false;
            }
        }
    }
    return out_len;
}

pub fn count(
    comptime simd: bool,
    words: *const [256]u64,
    rt_mask: u32,
    counts: *[16]u32,
    rt_coords: ?[*]u16,
) u32 {
    if (rt_mask == 0) {
        return if (simd) countNeon(false, words, 0, counts, null) else countScalar(false, words, 0, counts, null);
    }
    return if (simd) countNeon(true, words, rt_mask, counts, rt_coords) else countScalar(true, words, rt_mask, counts, rt_coords);
}
