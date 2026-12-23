package org.scamguard.parent;

import java.io.File;

/** Debug builds only: runs the family server by itself from an adb shell, for parent/tests/test_phone_server.py. */
public final class ServerCheck {
    public static void main(String[] args) throws Exception {
        File folder = new File(args[0]);
        FamilyServer server = new FamilyServer(new FamilyStore(folder, args[2]), new PlaceStore(folder));
        server.start(Integer.parseInt(args[1]));
        while (true) { Thread.sleep(500); server.save(); }
    }
}
