package nativecore;

import com.nativecore.ui.NativeCoreTheme;
import com.nativecore.ui.WorkbenchFrame;
import javax.swing.SwingUtilities;

/** Standalone NativeCore entry point: FlatLaf New UI + Rust core-server + C++ JAWT engine. */
public final class NativeCoreApp {
    private NativeCoreApp() { }

    public static void main(String[] args) {
        NativeCoreTheme.install();
        SwingUtilities.invokeLater(() -> new WorkbenchFrame().setVisible(true));
    }
}
