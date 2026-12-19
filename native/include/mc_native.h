#pragma once
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
uint32_t mc_native_abi_version(void);
/* Optional ABI 1 readout. Pass a PRIVATE writable copy of 256 packed words.
 * Returns 1..16 and replaces that many bytes at the start of scratch with
 * original IDs in first-seen order. Writes 4096 remapped indices to out.
 * Disjoint buffers only. -1 invalid scratch, -2 invalid output. */
int32_t mc_readout_palette4(uint64_t* scratch, size_t, uint32_t* out, size_t);
int32_t mc_readout_palette4_scalar(uint64_t* scratch, size_t, uint32_t* out, size_t);
/* Optional ABI 1 growth. Same scratch, order and error contract as readout.
 * Writes 342 disjoint 5-bit storage words, 12 entries per word, zero padding.
 * Caller must resolve distinct palette identities in the returned order. */
int32_t mc_grow_palette4(uint64_t* scratch, size_t, uint64_t* out, size_t);
int32_t mc_grow_palette4_scalar(uint64_t* scratch, size_t, uint64_t* out, size_t);
int32_t mc_pack_palette4(const uint32_t*, size_t, uint64_t*, size_t);
int32_t mc_pack_palette4_scalar(const uint32_t*, size_t, uint64_t*, size_t);
int32_t mc_pack_palette4_neon(const uint32_t*, size_t, uint64_t*, size_t);
/* Packs 1..16 contiguous 4096-value sections into 256 words each.
 * input_count must be a multiple of 4096; output_count must equal
 * (input_count / 4096) * 256. Returns the same statuses as mc_pack_palette4
 * (-1 invalid input/count, -2 invalid output/count, -3 invalid palette value).
 * Discard all output words if the return value is nonzero.
 */
int32_t mc_pack_palette4_batch(const uint32_t*, size_t, uint64_t*, size_t);
/* Optional ABI 1 4-bit block counting.
 * Counts occurrences of IDs 0..15 across 256 packed words (4096 voxels).
 * If rt_mask != 0, writes tagged coordinates (id << 12) | voxel_index in
 * strictly ascending voxel order to rt_coords (capacity must be 4096) and
 * returns the number of entries written (0..4096).
 * If rt_mask == 0, rt_coords may be NULL and 0 is returned.
 * Errors: -1 invalid words/len, -2 invalid counts/coords, -3 rt_mask > 0xFFFF,
 * -4 NEON unavailable. */
int32_t mc_count_palette4(const uint64_t* words, size_t word_count, uint32_t rt_mask,
                          uint32_t* counts, size_t counts_len,
                          uint16_t* rt_coords, size_t coords_cap);
int32_t mc_count_palette4_scalar(const uint64_t* words, size_t word_count, uint32_t rt_mask,
                                 uint32_t* counts, size_t counts_len,
                                 uint16_t* rt_coords, size_t coords_cap);
int32_t mc_count_palette4_neon(const uint64_t* words, size_t word_count, uint32_t rt_mask,
                               uint32_t* counts, size_t counts_len,
                               uint16_t* rt_coords, size_t coords_cap);
#ifdef __cplusplus
}
#endif
