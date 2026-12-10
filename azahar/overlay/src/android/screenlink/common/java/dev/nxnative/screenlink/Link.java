// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Native screen link (azahar/README.md)
package dev.nxnative.screenlink;

import java.io.Closeable;
import java.io.IOException;

/** A byte pipe to the other device over USB: HostLink when this device is the USB host, AccessoryLink when it is the accessory */
public interface Link extends Closeable {
    /** Reads up to len bytes (callers ask for Wire.CHUNK); blocks until some arrive; -1 at the end */
    int read(byte[] b, int off, int len) throws IOException;

    /** Writes len bytes (at most Wire.CHUNK) as one transfer */
    void write(byte[] b, int off, int len) throws IOException;

    /** For logs */
    String describe();
}
