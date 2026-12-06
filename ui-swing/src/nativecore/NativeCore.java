package nativecore;

import com.nativecore.ui.NativeCoreTheme;
import com.nativecore.ui.WorkbenchFrame;
import javax.swing.SwingUtilities;

/** Desktop entry point. Keeps JNI bridge in nativecore and boots com.nativecore.ui on Swing EDT. */
public final class NativeCore {
    private NativeCore() { }

    public static void main(String[] args) {
        NativeCoreTheme.install();
        SwingUtilities.invokeLater(() -> new WorkbenchFrame().setVisible(true));
    }
}
