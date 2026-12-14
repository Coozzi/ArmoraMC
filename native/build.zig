const std = @import("std");

pub fn build(b: *std.Build) void {
    const target = b.standardTargetOptions(.{});
    const optimize = b.standardOptimizeOption(.{});
    const module = b.createModule(.{
        .root_source_file = b.path("src/root.zig"),
        .target = target,
        .optimize = optimize,
    });
    const lib = b.addLibrary(.{
        .name = "mc_native",
        .linkage = .dynamic,
        .root_module = module,
    });
    b.installArtifact(lib);
    const tests = b.addTest(.{ .root_module = module });
    const check = b.step("test", "Compare scalar and vector implementations");
    check.dependOn(&b.addRunArtifact(tests).step);
}
