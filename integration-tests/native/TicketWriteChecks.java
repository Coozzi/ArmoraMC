package org.mcserver.acceleration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class TicketWriteChecks {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws IOException {
        String mode = args[0];
        boolean skip = mode.equals("skip");
        boolean compare = skip || mode.equals("observe");
        boolean track = Boolean.getBoolean("armoramc.trackTicketWrites");
        check(TicketWrites.ACTIVE == (compare || track));
        Path path = Files.createTempFile("armora-tickets-", ".dat");
        int[] writes = {0};
        try {
            byte[] a = {1, 2, 3};
            byte[] b = {1, 2, 4};
            Files.write(path, a);
            TicketWrites policy = new TicketWrites();
            TicketWrites.Writer writeA = () -> {
                writes[0]++;
                Files.write(path, a);
            };
            TicketWrites.Encoder encodeA = out -> out.write(a);
            policy.save(path, 3, encodeA, writeA);
            check(writes[0] == 1);
            policy.save(path, 3, encodeA, writeA);
            check(writes[0] == (skip ? 1 : 2));
            // Same length and common prefix must not hide a change.
            policy.save(path, 3, out -> out.write(b), () -> Files.write(path, b));
            check(Arrays.equals(Files.readAllBytes(path), b));
            policy.save(path, 3, encodeA, writeA);
            int count = writes[0];
            for (byte[] damaged : new byte[][] {{1, 2}, {1, 2, 3, 4}, b}) {
                Files.write(path, damaged);
                policy.save(path, 3, encodeA, writeA);
                check(writes[0] == ++count && Arrays.equals(Files.readAllBytes(path), a));
            }
            Files.delete(path);
            policy.save(path, 3, encodeA, writeA);
            check(writes[0] == ++count && Arrays.equals(Files.readAllBytes(path), a));
            policy.save(path, 65537, out -> { throw new AssertionError(); }, writeA);
            check(writes[0] == ++count);
            policy.save(path, 3, out -> { throw new IOException("comparison failed"); }, writeA);
            check(writes[0] == ++count);
            // Model an I/O failure after the bytes became visible, before successful close.
            try {
                policy.save(path, 3, out -> out.write(b), () -> {
                    Files.write(path, b);
                    throw new IOException("failed close");
                });
                throw new AssertionError();
            } catch (IOException expected) {
                check(expected.getMessage().equals("failed close"));
            }
            policy.save(path, 3, out -> out.write(b), () -> {
                writes[0]++;
                Files.write(path, b);
            });
            check(writes[0] == ++count);
            new TicketWrites().save(path, 3, out -> out.write(b), () -> writes[0]++);
            check(writes[0] == ++count);
            if (track) {
                check(TicketWrites.status().startsWith(mode + " identical=" + (compare ? 1 : 0)
                    + " skipped=" + (skip ? 1 : 0) + " written=" + (skip ? 11 : 12) + " failed=1 "));
            }
            System.out.println("PASS " + TicketWrites.status());
        } finally {
            Files.deleteIfExists(path);
        }
    }
}
