#define _POSIX_C_SOURCE 200809L
#include <dlfcn.h>
#include <inttypes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>

enum { INPUT_WORDS = 4096, OUTPUT_WORDS = 256, CORPUS_BATCHES = 64 };

typedef uint32_t (*abi_fn)(void);
typedef int32_t (*pack_fn)(const uint32_t *, size_t, uint64_t *, size_t);

static uint32_t inputs[CORPUS_BATCHES][INPUT_WORDS];
static uint64_t outputs[OUTPUT_WORDS];
static volatile uint64_t timing_sink;

static int fail(const char *message) {
    fprintf(stderr, "FAIL: %s\n", message);
    return 1;
}

static uint32_t next_random(uint32_t *state) {
    uint32_t x = *state;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    *state = x;
    return x;
}

static uint64_t reference_word(const uint32_t *in, size_t word) {
    uint64_t packed = 0;
    size_t start = word * 16;
    for (size_t i = 0; i < 16; ++i)
        packed |= (uint64_t)(in[start + i] & 15u) << (i * 4);
    return packed;
}

static uint64_t checksum(const uint64_t *words) {
    uint64_t sum = UINT64_C(0x9e3779b97f4a7c15);
    for (size_t i = 0; i < OUTPUT_WORDS; ++i)
        sum = (sum ^ words[i]) * UINT64_C(0x100000001b3);
    return sum;
}

static double seconds_between(struct timespec a, struct timespec b) {
    return (double)(b.tv_sec - a.tv_sec) +
           (double)(b.tv_nsec - a.tv_nsec) / 1000000000.0;
}

static double time_kernel(pack_fn fn, unsigned round, double target_seconds,
                          uint64_t *sum_out, uint64_t *batches_out) {
    struct timespec begin, now;
    uint64_t sum = UINT64_C(0xcbf29ce484222325);
    if (clock_gettime(CLOCK_MONOTONIC, &begin) != 0) return -1.0;
    unsigned batch = round % CORPUS_BATCHES;
    uint64_t batches = 0;
    do {
        if (fn(inputs[batch], INPUT_WORDS, outputs, OUTPUT_WORDS) != 0)
            return -1.0;
        sum = (sum ^ checksum(outputs)) * UINT64_C(0x100000001b3);
        ++batches;
        batch = (batch + 1) % CORPUS_BATCHES;
        if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return -1.0;
    } while (seconds_between(begin, now) < target_seconds);
    timing_sink ^= sum;
    *sum_out = sum;
    *batches_out = batches;
    return seconds_between(begin, now);
}

int main(int argc, char **argv) {
    if (argc != 2) return fail("usage: android_probe <path-to-native-library>");
    void *library = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (library == NULL) {
        fprintf(stderr, "FAIL: dlopen: %s\n", dlerror());
        return 1;
    }

    dlerror();
    abi_fn abi = (abi_fn)dlsym(library, "mc_native_abi_version");
    pack_fn dispatch = (pack_fn)dlsym(library, "mc_pack_palette4");
    pack_fn scalar = (pack_fn)dlsym(library, "mc_pack_palette4_scalar");
    pack_fn neon = (pack_fn)dlsym(library, "mc_pack_palette4_neon");
    const char *symbol_error = dlerror();
    if (symbol_error != NULL || abi == NULL || dispatch == NULL || scalar == NULL || neon == NULL) {
        fprintf(stderr, "FAIL: dlsym: %s\n", symbol_error != NULL ? symbol_error : "missing symbol");
        dlclose(library);
        return 1;
    }
    if (abi() != 1) {
        fprintf(stderr, "FAIL: ABI version was %" PRIu32 ", expected 1\n", abi());
        dlclose(library);
        return 1;
    }
    printf("ABI: 1; all four symbols loaded\n");

    uint32_t known[INPUT_WORDS];
    for (size_t i = 0; i < INPUT_WORDS; ++i) known[i] = (uint32_t)(i % 16);
    if (scalar(known, INPUT_WORDS, outputs, OUTPUT_WORDS) != 0 ||
        outputs[0] != UINT64_C(0xfedcba9876543210)) {
        dlclose(library);
        return fail("known first packed word mismatch");
    }
    printf("Known word: %016" PRIx64 " (expected fedcba9876543210)\n", outputs[0]);

    if (scalar(NULL, INPUT_WORDS, outputs, OUTPUT_WORDS) != -1 ||
        scalar(known, INPUT_WORDS - 1, outputs, OUTPUT_WORDS) != -1 ||
        scalar(known, INPUT_WORDS, outputs, OUTPUT_WORDS - 1) != -2) {
        dlclose(library);
        return fail("argument error codes -1/-2 mismatch");
    }
    known[INPUT_WORDS - 1] = 16;
    if (scalar(known, INPUT_WORDS, outputs, OUTPUT_WORDS) != -3 ||
        neon(known, INPUT_WORDS, outputs, OUTPUT_WORDS) != -3 ||
        dispatch(known, INPUT_WORDS, outputs, OUTPUT_WORDS) != -3) {
        dlclose(library);
        return fail("invalid palette error code -3 mismatch");
    }

    uint32_t state = UINT32_C(2662);
    uint64_t ref[OUTPUT_WORDS], scalar_out[OUTPUT_WORDS], neon_out[OUTPUT_WORDS], dispatch_out[OUTPUT_WORDS];
    uint64_t aggregate = UINT64_C(0x6a09e667f3bcc909);
    for (unsigned batch = 0; batch < 10000; ++batch) {
        for (size_t i = 0; i < INPUT_WORDS; ++i)
            known[i] = batch == 0 ? 0u : batch == 1 ? 15u : next_random(&state) & 15u;
        for (size_t w = 0; w < OUTPUT_WORDS; ++w) ref[w] = reference_word(known, w);
        if (scalar(known, INPUT_WORDS, scalar_out, OUTPUT_WORDS) != 0 ||
            neon(known, INPUT_WORDS, neon_out, OUTPUT_WORDS) != 0 ||
            dispatch(known, INPUT_WORDS, dispatch_out, OUTPUT_WORDS) != 0) {
            dlclose(library);
            return fail("packing call failed during randomized batches");
        }
        for (size_t w = 0; w < OUTPUT_WORDS; ++w) {
            if (scalar_out[w] != ref[w] || neon_out[w] != ref[w] || dispatch_out[w] != ref[w]) {
                fprintf(stderr, "FAIL: mismatch at batch %u word %zu\n", batch, w);
                dlclose(library);
                return 1;
            }
        }
        for (size_t i = 0; i < INPUT_WORDS; ++i) {
            uint32_t unpacked = (uint32_t)((ref[i / 16] >> ((i % 16) * 4)) & 15u);
            if (unpacked != known[i]) {
                fprintf(stderr, "FAIL: roundtrip mismatch at batch %u input %zu\n", batch, i);
                dlclose(library);
                return 1;
            }
        }
        aggregate = (aggregate ^ checksum(ref)) * UINT64_C(0x100000001b3);
    }
    printf("Randomized: 10000 batches passed; reference checksum %016" PRIx64 "\n", aggregate);

    for (unsigned b = 0; b < CORPUS_BATCHES; ++b)
        for (size_t i = 0; i < INPUT_WORDS; ++i)
            inputs[b][i] = next_random(&state) & 15u;
    for (unsigned round = 0; round < 3; ++round) {
        uint64_t ignored, count;
        if (time_kernel(scalar, round, 0.020, &ignored, &count) < 0.0 ||
            time_kernel(neon, round, 0.020, &ignored, &count) < 0.0) {
            dlclose(library);
            return fail("timing warmup failed");
        }
    }
    puts("Timing: ns/batch, 3 alternating rounds (~300 ms per kernel)");
    for (unsigned round = 0; round < 3; ++round) {
        uint64_t scalar_sum, neon_sum, scalar_count, neon_count;
        double scalar_s, neon_s;
        if ((round & 1u) == 0) {
            scalar_s = time_kernel(scalar, round, 0.300, &scalar_sum, &scalar_count);
            neon_s = time_kernel(neon, round, 0.300, &neon_sum, &neon_count);
        } else {
            neon_s = time_kernel(neon, round, 0.300, &neon_sum, &neon_count);
            scalar_s = time_kernel(scalar, round, 0.300, &scalar_sum, &scalar_count);
        }
        if (scalar_s < 0.0 || neon_s < 0.0) {
            dlclose(library);
            return fail("timed packing call failed");
        }
        printf("round %u: scalar %.1f, NEON %.1f ns/batch\n", round + 1,
               scalar_s * 1e9 / (double)scalar_count,
               neon_s * 1e9 / (double)neon_count);
        timing_sink ^= scalar_sum ^ neon_sum;
    }
    printf("PASS: timing checksum guard %016" PRIx64 "\n", timing_sink);
    dlclose(library);
    return 0;
}
