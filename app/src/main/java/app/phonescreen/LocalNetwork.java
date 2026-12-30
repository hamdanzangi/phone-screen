package app.phonescreen;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The phone's addresses on Wi-Fi, its own hotspot or a USB cable. Never on mobile data. */
class LocalNetwork {
    private static final String[] LOCAL = {"wlan", "swlan", "ap", "softap", "eth", "rndis", "usb", "ncm", "bt-pan"};

    static List<InetAddress> addresses() {
        List<InetAddress> found = new ArrayList<>();
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || !isLocal(network.getName())) continue;
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (address instanceof Inet4Address && !address.isLinkLocalAddress()) found.add(address);
                }
            }
        } catch (SocketException noNetwork) {
            // Then there is no address.
        }
        return found;
    }

    private static boolean isLocal(String name) {
        for (String prefix : LOCAL) {
            if (name.startsWith(prefix)) return true;
        }
        return false;
    }
}
