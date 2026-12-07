package dev.nativecore.ide;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Generates idiomatic React Native / Expo Router / NativeWind screens, components, and hooks.
 */
public final class NewReactNativeFileAction extends DumbAwareAction {
    public enum Kind {
        EXPO_SCREEN("Expo Router Screen", "tsx", true),
        EXPO_LAYOUT("Expo Router Layout (_layout)", "tsx", true),
        RN_COMPONENT("React Native Component (StyleSheet)", "tsx", false),
        NATIVEWIND_COMPONENT("NativeWind Component (className)", "tsx", false),
        REANIMATED_COMPONENT("Reanimated Animated Component", "tsx", false),
        CUSTOM_HOOK("Custom React Hook (use...)", "ts", false);

        final String label;
        final String tsExt;
        final boolean routeTemplate;

        Kind(String label, String tsExt, boolean routeTemplate) {
            this.label = label;
            this.tsExt = tsExt;
            this.routeTemplate = routeTemplate;
        }

        @Override public String toString() { return label; }
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        if (project == null) return;
        VirtualFile selected = event.getData(CommonDataKeys.VIRTUAL_FILE);
        VirtualFile targetDir = selected != null && !selected.isDirectory() ? selected.getParent() : selected;
        openWizardForProject(project, targetDir);
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        event.getPresentation().setEnabledAndVisible(event.getProject() != null);
    }

    public static void openWizardForProject(@NotNull Project project, @Nullable VirtualFile initialDir) {
        String basePath = project.getBasePath();
        if (basePath == null) return;
        Path root = Path.of(basePath);
        boolean ts = Files.isRegularFile(root.resolve("tsconfig.json"));
        Path defaultDir = resolveDefaultTargetDir(root, initialDir);

        WizardDialog dialog = new WizardDialog(project, root, defaultDir, ts);
        if (!dialog.showAndGet()) return;

        Kind kind = (Kind) dialog.kindBox.getSelectedItem();
        String rawName = dialog.nameField.getText().trim();
        Path folder = Path.of(dialog.folderField.getText().trim());
        boolean useTs = dialog.tsCheck.isSelected();

        String fileName = buildFileName(rawName, kind, useTs);
        String symbol = buildComponentSymbol(rawName);
        String content = renderTemplate(kind, symbol, useTs);

        WriteCommandAction.runWriteCommandAction(project, "Create " + fileName, null, () -> {
            try {
                VirtualFile vDir = VfsUtil.createDirectoryIfMissing(folder.toString());
                if (vDir == null) throw new IOException("Cannot create directory: " + folder);
                VirtualFile existing = vDir.findChild(fileName);
                if (existing != null) {
                    new OpenFileDescriptor(project, existing).navigate(true);
                    return;
                }
                VirtualFile created = vDir.createChildData(NewReactNativeFileAction.class, fileName);
                created.setBinaryContent(content.getBytes(StandardCharsets.UTF_8));
                LocalFileSystem.getInstance().refresh(true);
                new OpenFileDescriptor(project, created).navigate(true);
                NativeCoreProjectService.get(project).refreshReactNative();
            } catch (IOException ex) {
                NativeCoreProjectService.get(project).error("Could not create file: " + ex.getMessage());
            }
        });
    }

    private static Path resolveDefaultTargetDir(Path root, @Nullable VirtualFile initialDir) {
        if (initialDir != null) {
            return Path.of(initialDir.getPath());
        }
        for (String rel : new String[]{"src/app", "app", "src/components", "components", "src"}) {
            Path p = root.resolve(rel);
            if (Files.isDirectory(p)) return p;
        }
        return root;
    }

    private static String buildFileName(String rawName, Kind kind, boolean ts) {
        if (kind == Kind.EXPO_LAYOUT) {
            return "_layout." + (ts ? "tsx" : "jsx");
        }
        String base = rawName.replaceAll("\\.(tsx|jsx|ts|js)$", "");
        if (kind == Kind.CUSTOM_HOOK && !base.startsWith("use")) {
            base = "use" + Character.toUpperCase(base.charAt(0)) + base.substring(1);
        }
        String ext = ts ? kind.tsExt : ("ts".equals(kind.tsExt) ? "js" : "jsx");
        return base + "." + ext;
    }

    private static String buildComponentSymbol(String rawName) {
        String clean = rawName.replaceAll("\\.(tsx|jsx|ts|js)$", "").replaceAll("[^A-Za-z0-9]", "");
        if (clean.isEmpty()) return "GeneratedScreen";
        return Character.toUpperCase(clean.charAt(0)) + clean.substring(1);
    }

    private static String renderTemplate(Kind kind, String symbol, boolean ts) {
        return switch (kind) {
            case EXPO_SCREEN -> """
                import { StyleSheet, Text, View } from 'react-native';
                import { Stack } from 'expo-router';

                export default function %sScreen() {
                  return (
                    <View style={styles.container}>
                      <Stack.Screen options={{ title: '%s' }} />
                      <Text style={styles.title}>%s</Text>
                    </View>
                  );
                }

                const styles = StyleSheet.create({
                  container: {
                    flex: 1,
                    alignItems: 'center',
                    justifyContent: 'center',
                    padding: 20,
                  },
                  title: {
                    fontSize: 20,
                    fontWeight: '600',
                  },
                });
                """.formatted(symbol, symbol, symbol);
            case EXPO_LAYOUT -> """
                import { Stack } from 'expo-router';

                export default function %sLayout() {
                  return (
                    <Stack screenOptions={{ headerShown: true }} />
                  );
                }
                """.formatted(symbol);
            case RN_COMPONENT -> ts
                ? """
                import { StyleSheet, Text, View } from 'react-native';

                export interface %sProps {
                  title?: string;
                }

                export function %s({ title = '%s' }: %sProps) {
                  return (
                    <View style={styles.card}>
                      <Text style={styles.label}>{title}</Text>
                    </View>
                  );
                }

                const styles = StyleSheet.create({
                  card: {
                    padding: 16,
                    borderRadius: 12,
                  },
                  label: {
                    fontSize: 16,
                    fontWeight: '600',
                  },
                });
                """.formatted(symbol, symbol, symbol, symbol)
                : """
                import { StyleSheet, Text, View } from 'react-native';

                export function %s({ title = '%s' }) {
                  return (
                    <View style={styles.card}>
                      <Text style={styles.label}>{title}</Text>
                    </View>
                  );
                }

                const styles = StyleSheet.create({
                  card: {
                    padding: 16,
                    borderRadius: 12,
                  },
                  label: {
                    fontSize: 16,
                    fontWeight: '600',
                  },
                });
                """.formatted(symbol, symbol);
            case NATIVEWIND_COMPONENT -> """
                import { Pressable, Text, View } from 'react-native';

                export function %s(%s) {
                  return (
                    <View className="rounded-2xl bg-zinc-900 p-4 border border-zinc-800">
                      <Text className="text-base font-semibold text-white">{title}</Text>
                      <Pressable className="mt-3 rounded-lg bg-blue-600 px-4 py-2 active:opacity-80">
                        <Text className="text-center font-medium text-white">Continue</Text>
                      </Pressable>
                    </View>
                  );
                }
                """.formatted(symbol, ts ? "{ title = '" + symbol + "' }: { title?: string }" : "{ title = '" + symbol + "' }");
            case REANIMATED_COMPONENT -> """
                import { Pressable, StyleSheet, Text } from 'react-native';
                import Animated, { useAnimatedStyle, useSharedValue, withSpring } from 'react-native-reanimated';

                export function %s() {
                  const scale = useSharedValue(1);
                  const animatedStyle = useAnimatedStyle(() => ({
                    transform: [{ scale: scale.value }],
                  }));

                  return (
                    <Pressable
                      onPressIn={() => { scale.value = withSpring(0.96); }}
                      onPressOut={() => { scale.value = withSpring(1); }}
                    >
                      <Animated.View style={[styles.box, animatedStyle]}>
                        <Text style={styles.text}>%s</Text>
                      </Animated.View>
                    </Pressable>
                  );
                }

                const styles = StyleSheet.create({
                  box: {
                    paddingVertical: 14,
                    paddingHorizontal: 20,
                    borderRadius: 12,
                    backgroundColor: '#3574F0',
                  },
                  text: {
                    color: '#FFFFFF',
                    fontWeight: '600',
                  },
                });
                """.formatted(symbol, symbol);
            case CUSTOM_HOOK -> {
                String hookName = symbol.startsWith("Use")
                    ? Character.toLowerCase(symbol.charAt(0)) + symbol.substring(1)
                    : "use" + symbol;
                yield ts
                    ? """
                    import { useCallback, useState } from 'react';

                    export function %s<T>(initialValue: T) {
                      const [value, setValue] = useState<T>(initialValue);
                      const reset = useCallback(() => setValue(initialValue), [initialValue]);
                      return { value, setValue, reset };
                    }
                    """.formatted(hookName)
                    : """
                    import { useCallback, useState } from 'react';

                    export function %s(initialValue) {
                      const [value, setValue] = useState(initialValue);
                      const reset = useCallback(() => setValue(initialValue), [initialValue]);
                      return { value, setValue, reset };
                    }
                    """.formatted(hookName);
            }
        };
    }

    private static final class WizardDialog extends DialogWrapper {
        final JComboBox<Kind> kindBox = new JComboBox<>(Kind.values());
        final JTextField nameField = new JTextField("Profile", 24);
        final JTextField folderField = new JTextField(28);
        final JCheckBox tsCheck = new JCheckBox("TypeScript (.tsx / .ts)", true);

        WizardDialog(Project project, Path root, Path defaultDir, boolean ts) {
            super(project);
            setTitle("New React Native Screen / Component");
            folderField.setText(defaultDir.toString());
            tsCheck.setSelected(ts);
            kindBox.addActionListener(e -> {
                Kind k = (Kind) kindBox.getSelectedItem();
                if (k == Kind.EXPO_LAYOUT) {
                    nameField.setText("_layout");
                } else if (k == Kind.CUSTOM_HOOK && "Profile".equals(nameField.getText())) {
                    nameField.setText("useToggle");
                }
            });
            init();
        }

        @Override
        protected @Nullable JComponent createCenterPanel() {
            JPanel panel = new JPanel(new GridLayout(4, 2, 8, 8));
            panel.add(new JLabel("Template:"));
            panel.add(kindBox);
            panel.add(new JLabel("Name / Route Segment:"));
            panel.add(nameField);
            panel.add(new JLabel("Target Directory:"));
            panel.add(folderField);
            panel.add(new JLabel("Language:"));
            panel.add(tsCheck);
            return panel;
        }

        @Override
        protected @Nullable ValidationInfo doValidate() {
            String n = nameField.getText().trim();
            if (n.isEmpty() || !n.matches("[A-Za-z0-9._\\[\\]-]+")) {
                return new ValidationInfo("Enter a valid React Native file or route segment name.", nameField);
            }
            if (folderField.getText().trim().isEmpty()) {
                return new ValidationInfo("Enter a target directory inside your workspace.", folderField);
            }
            return null;
        }
    }
}
