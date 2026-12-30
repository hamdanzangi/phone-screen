package app.phonescreen;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.GestureDescription.StrokeDescription;
import android.accessibilityservice.InputMethod;
import android.annotation.TargetApi;
import android.graphics.Path;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;

import java.util.ArrayDeque;

/** Touches the screen and types on behalf of the laptop. Everything here runs on the main thread. */
public class ControlService extends AccessibilityService {
    static final boolean POSSIBLE = true;
    static ControlService instance;

    @Override
    protected void onServiceConnected() {
        instance = this;
        ScreenService.controlChanged();
    }

    @Override
    public void onDestroy() {
        instance = null;
        ScreenService.controlChanged();
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    // -- touch ----------------------------------------------------------------------
    // Android takes a gesture in pieces, one at a time, each going on where the last one
    // ended. Whatever the mouse does meanwhile waits here and becomes the next piece.
    private record Touch(String action, float x, float y, long time) {
    }

    private static final int MIN_PIECE_MS = 10;
    private static final int MAX_PIECE_MS = 100;

    private final ArrayDeque<Touch> touches = new ArrayDeque<>();
    private StrokeDescription finger; // null while no finger is down
    private float lastX;
    private float lastY;
    private boolean busy;

    void touch(String action, float x, float y) {
        touches.add(new Touch(action, x, y, System.currentTimeMillis()));
        if (!busy) nextPiece();
    }

    private void nextPiece() {
        if (finger == null) {
            while (!touches.isEmpty() && !touches.peek().action.equals("down")) touches.poll();
            Touch down = touches.poll();
            if (down == null) return;
            dispatch(new StrokeDescription(pathFrom(down.x, down.y), 0, MIN_PIECE_MS, true), down.x, down.y, true);
            return;
        }
        if (touches.isEmpty()) return; // the finger rests where it is
        Path path = pathFrom(lastX, lastY);
        float x = lastX;
        float y = lastY;
        long start = touches.peek().time;
        long end = start;
        boolean stays = true;
        while (stays && !touches.isEmpty()) {
            if (touches.peek().action.equals("down")) {
                stays = false; // the end of the previous touch got lost
                break;
            }
            Touch next = touches.poll();
            end = next.time;
            if (!next.action.equals("move")) stays = false;
            if (next.action.equals("cancel") || (next.x == x && next.y == y)) continue;
            path.lineTo(next.x, next.y);
            x = next.x;
            y = next.y;
        }
        long duration = Math.max(MIN_PIECE_MS, Math.min(MAX_PIECE_MS, end - start));
        dispatch(finger.continueStroke(path, 0, duration, stays), x, y, stays);
    }

    private static Path pathFrom(float x, float y) {
        Path path = new Path();
        path.moveTo(x, y);
        return path;
    }

    private void dispatch(StrokeDescription stroke, float endX, float endY, boolean stays) {
        lastX = endX;
        lastY = endY;
        finger = stays ? stroke : null;
        busy = dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gesture) {
                busy = false;
                nextPiece();
            }

            @Override
            public void onCancelled(GestureDescription gesture) {
                busy = false; // someone touched the phone itself
                finger = null;
                nextPiece();
            }
        }, null);
        if (!busy) finger = null;
    }

    // -- buttons and typing -----------------------------------------------------------
    void press(String button) {
        switch (button) {
            case "back" -> performGlobalAction(GLOBAL_ACTION_BACK);
            case "home" -> performGlobalAction(GLOBAL_ACTION_HOME);
            case "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS);
            case "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            case "louder" -> volume(AudioManager.ADJUST_RAISE);
            case "quieter" -> volume(AudioManager.ADJUST_LOWER);
            case "enter" -> enter();
            case "backspace" -> key(KeyEvent.KEYCODE_DEL);
            case "delete" -> key(KeyEvent.KEYCODE_FORWARD_DEL);
            case "left" -> key(KeyEvent.KEYCODE_DPAD_LEFT);
            case "right" -> key(KeyEvent.KEYCODE_DPAD_RIGHT);
            case "up" -> key(KeyEvent.KEYCODE_DPAD_UP);
            case "down" -> key(KeyEvent.KEYCODE_DPAD_DOWN);
            case "tab" -> key(KeyEvent.KEYCODE_TAB);
            default -> {
                // A button this version doesn't have.
            }
        }
    }

    private void volume(int direction) {
        getSystemService(AudioManager.class).adjustVolume(direction, AudioManager.FLAG_SHOW_UI);
    }

    void type(String text) {
        if (Build.VERSION.SDK_INT < 33 || !Keyboard.type(this, text)) edit(text, 0, 0);
    }

    private void enter() {
        if (Build.VERSION.SDK_INT >= 33 && Keyboard.enter(this)) return;
        AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (node == null) return;
        if (node.isMultiLine()) {
            edit("\n", 0, 0);
        } else if (Build.VERSION.SDK_INT >= 30) {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        }
    }

    private void key(int code) {
        if (Build.VERSION.SDK_INT >= 33 && Keyboard.press(this, code)) return;
        if (code == KeyEvent.KEYCODE_DEL) edit("", 1, 0);
        else if (code == KeyEvent.KEYCODE_FORWARD_DEL) edit("", 0, 1);
    }

    /** Android 13 and later let us type like a keyboard. Each method is false if no text field is in use. */
    @TargetApi(33)
    private static class Keyboard {
        private static InputMethod.AccessibilityInputConnection field(ControlService service) {
            InputMethod keyboard = service.getInputMethod();
            return keyboard == null || !keyboard.getCurrentInputStarted() ? null : keyboard.getCurrentInputConnection();
        }

        static boolean type(ControlService service, String text) {
            InputMethod.AccessibilityInputConnection field = field(service);
            if (field != null) field.commitText(text, 1, null);
            return field != null;
        }

        static boolean press(ControlService service, int code) {
            InputMethod.AccessibilityInputConnection field = field(service);
            if (field == null) return false;
            field.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
            field.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
            return true;
        }

        /** Search, Send, Next and so on where the field offers it, else a new line. */
        static boolean enter(ControlService service) {
            InputMethod.AccessibilityInputConnection field = field(service);
            if (field == null) return false;
            EditorInfo info = service.getInputMethod().getCurrentInputEditorInfo();
            int options = info == null ? 0 : info.imeOptions;
            int action = options & EditorInfo.IME_MASK_ACTION;
            boolean hasAction = action != EditorInfo.IME_ACTION_UNSPECIFIED && action != EditorInfo.IME_ACTION_NONE
                    && (options & EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0;
            if (!hasAction) return press(service, KeyEvent.KEYCODE_ENTER);
            field.performEditorAction(action);
            return true;
        }
    }

    // Before Android 13 the whole content of the field has to be replaced instead. Passwords
    // can't be read back, so remember what was typed into the field so far.
    private AccessibilityNodeInfo passwordField;
    private String password = "";

    private void edit(String insert, int removeBefore, int removeAfter) {
        AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (node == null || !node.refresh() || !node.isEditable()) return;
        CharSequence content = node.isShowingHintText() ? null : node.getText();
        String text = content == null ? "" : content.toString();
        if (node.isPassword()) {
            boolean same = node.equals(passwordField) && password.length() == text.length();
            text = same ? password : "";
        }
        int start = node.getTextSelectionStart();
        int end = node.getTextSelectionEnd();
        if (start < 0 || end < start || end > text.length()) start = end = text.length();
        if (start == end) {
            start = Math.max(0, start - removeBefore);
            end = Math.min(text.length(), end + removeAfter);
        }
        String result = text.substring(0, start) + insert + text.substring(end);
        if (node.isPassword()) {
            passwordField = node;
            password = result;
        }
        Bundle value = new Bundle();
        value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, result);
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value);
        Bundle cursor = new Bundle();
        cursor.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + insert.length());
        cursor.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + insert.length());
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, cursor);
    }
}
