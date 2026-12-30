package app.phonescreen;

/** This version only shows the screen, so Android has no reason to treat the app as a sensitive one. */
class ControlService {
    static final boolean POSSIBLE = false;
    static final ControlService instance = null;

    void touch(String action, float x, float y) {
    }

    void press(String button) {
    }

    void type(String text) {
    }
}
