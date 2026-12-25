package com.nativecore.ui;

import nativecore.BackendBridge.AvdInfo;
import nativecore.BackendBridge.DeviceInfo;
import nativecore.BackendBridge.SdkStatus;
import nativecore.BackendBridge.SystemImageInfo;
import javax.swing.*;
import static com.nativecore.ui.DeviceChrome.*;
import java.io.IOException;
import java.awt.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public final class DeviceManagerPanel extends IslandCard {
    public record State(
        SdkStatus sdk,
        List<AvdInfo> avds,
        List<DeviceInfo> devices,
        List<SystemImageInfo> systemImages
    ) {}

    public interface Controller {
        void loadState(Consumer<State> onLoaded, Consumer<String> onError);
        CompletableFuture<String> launchAvd(String avdName, boolean coldBoot, boolean docked);
        CompletableFuture<Void> stopEmulator(String serial);
        CompletableFuture<Void> wipeAvd(String avdName);
        CompletableFuture<Void> createAvd(String avdName, String systemImagePkg, String deviceProfile);
        CompletableFuture<Void> deleteAvd(String avdName);
        void openInRunningDevices(String serial);
    }

    private final Controller controller;
    private final JPanel rows = surface(null);
    private final JLabel status = label("", MUTED);
    private final JTextField search = new JTextField();
    private final JButton create = button("+ Create", "Create Virtual Device", this::createDevice);
    private final JButton pair = button("Pair Wi-Fi", "Pair using wireless debugging", this::pair);
    private final JPanel filters = surface(new FlowLayout(FlowLayout.LEFT, 2, 0));
    private String filter = "All";
    private final java.util.Map<String,String[]> specs = new java.util.HashMap<>();
    private State state;
    private boolean busy;
    private int generation;
    private final java.util.Map<String,String> disk = new java.util.HashMap<>();

    public DeviceManagerPanel(Controller controller) {
        super(new BorderLayout());
        this.controller = controller;
        setEmbeddedChrome(true);
        rows.setBackground(CANVAS);
        rows.setLayout(new BoxLayout(rows,BoxLayout.Y_AXIS));
        create.setSelected(true);
        create.setForeground(CANVAS);
        create.setBackground(AMBER);
        create.setEnabled(false);
        pair.setEnabled(false);
        JPanel top = surface(new GridLayout(2,1,0,6));
        top.setBorder(BorderFactory.createEmptyBorder(8,8,8,8));
        JPanel actions = surface(new BorderLayout());
        JPanel left = surface(new FlowLayout(FlowLayout.LEFT,3,0));
        left.add(create);
        left.add(pair);
        actions.add(left);
        actions.add(icon("icons/refresh.svg","Refresh devices",this::refresh),BorderLayout.EAST);
        top.add(actions);
        for (String name : List.of("All","Virtual","Physical")) {
            filters.add(button(name, "Show "+name.toLowerCase()+" devices", () -> {
                filter = name;
                render();
            }));
        }
        JPanel line = surface(new BorderLayout(6,0));
        line.add(filters,BorderLayout.WEST);
        search.setBackground(CANVAS);
        search.setForeground(TEXT);
        search.setCaretColor(TEXT);
        search.putClientProperty("JTextField.placeholderText","Search devices");
        search.setToolTipText("Search devices");
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { render(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { render(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { render(); }
        });
        line.add(search);
        top.add(line);
        add(top,BorderLayout.NORTH);
        var pane = scroll(rows);
        pane.getVerticalScrollBar().setUnitIncrement(54);
        add(pane);
        status.setOpaque(true);
        status.setBackground(PANEL);
        status.setBorder(BorderFactory.createEmptyBorder(5,10,5,10));
        add(status,BorderLayout.SOUTH);
    }

    public void refresh() {
        if (busy) return;
        int request = ++generation;
        status.setText("Checking devices…");
        controller.loadState(data -> SwingUtilities.invokeLater(() -> {
            if (request != generation) return;
            state = data;
            disk.clear();
            specs.clear();
            render();
            status.setText(data.sdk().ready() ? " " : "Android SDK unavailable");
            CompletableFuture.runAsync(() -> {
                for (var avd : data.avds()) {
                    try {
                        String size = DeviceFiles.size(data.sdk(),avd.name());
                        SwingUtilities.invokeLater(() -> {
                            if (generation != request) return;
                            disk.put(avd.name(),size);
                            for (Component c : rows.getComponents())
                                if (avd.name().equals(c.getName())) ((JLabel)((JPanel)c).getClientProperty("size")).setText(size);
                        });
                    } catch (IOException ignored) { /* No local AVD folder. */ }
                }
                for (var device : data.devices()) {
                    if (!"device".equals(device.state()) || data.avds().stream().anyMatch(a -> a.runningSerial().equals(device.id()))) continue;
                    try {
                        String[] values = DeviceFiles.specs(data.sdk(),device.id());
                        SwingUtilities.invokeLater(() -> {
                            if (generation != request) return;
                            specs.put(device.id(),values);
                            render();
                        });
                    } catch (IOException ignored) { /* Serial remains visible if ADB disconnects. */ }
                }
            });
        }), message -> SwingUtilities.invokeLater(() -> {
            if (generation == request) status.setText(message);
        }));
    }

    private void render() {
        for (var c : filters.getComponents()) {
            JButton b = (JButton)c;
            b.setSelected(filter.equals(b.getText()));
            b.setForeground(b.isSelected() ? AMBER : MUTED);
        }
        if (state == null) return;
        create.setEnabled(!busy && !state.sdk().avdmanager().isBlank());
        pair.setEnabled(!busy && !state.sdk().adb().isBlank());
        rows.removeAll();
        for (var a : state.avds()) {
            String spec = a.resolution().replace(" @ "," • ")+" • "+a.abi();
            row(a,a.displayName().isBlank()?a.name():a.displayName(),spec,a.runningSerial(),true);
        }
        for (var dev : state.devices()) {
            if (state.avds().stream().anyMatch(a -> a.runningSerial().equals(dev.id()))) continue;
            boolean online = dev.state().equals("device") || dev.state().isEmpty();
            var props = specs.get(dev.id());
            row(null,dev.name(),props==null ? dev.id()+" • "+dev.state() : props[0],
                online ? dev.id() : "",dev.kind().equals("emulator"));
        }
        if (rows.getComponentCount()==0) {
            JLabel empty = label("No matching devices",MUTED);
            empty.setBorder(BorderFactory.createEmptyBorder(16,12,16,12));
            rows.add(empty);
        }
        rows.revalidate();
        rows.repaint();
    }

    private void row(AvdInfo avd,String name,String spec,String serial,boolean virtual) {
        if (filter.equals(virtual ? "Physical":"Virtual")) return;
        String api = avd==null ? (specs.containsKey(serial) ? "API "+specs.get(serial)[1] : "") : "API "+avd.apiText();
        if (!(name+" "+spec+" "+api+" "+serial).toLowerCase(java.util.Locale.ROOT)
                .contains(search.getText().strip().toLowerCase(java.util.Locale.ROOT))) return;
        boolean live = !serial.isBlank();
        JPanel row = surface(new BorderLayout(6,0));
        row.setBackground(CANVAS);
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0,0,1,0,LINE),
            BorderFactory.createEmptyBorder(6,8,6,6)));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE,54));
        row.setPreferredSize(new Dimension(0,54));
        row.setMinimumSize(new Dimension(0,54));
        JLabel phone = label("●", live ? MINT : MUTED);
        phone.setIcon(NativeCoreTheme.svg("icons/smartphone.svg",16,TEXT));
        phone.setToolTipText(live ? serial : "Offline");
        row.add(phone,BorderLayout.WEST);
        JPanel info = surface(new BorderLayout());
        info.setOpaque(false);
        JLabel title = label(name,TEXT);
        title.setFont(title.getFont().deriveFont(Font.BOLD));
        title.setToolTipText(name);
        if (api.isEmpty()) info.add(title,BorderLayout.NORTH);
        JLabel sub = label(spec,MUTED);
        sub.setFont(sub.getFont().deriveFont(11f));
        sub.setToolTipText(spec);
        info.add(sub,BorderLayout.SOUTH);
        JPanel end = surface(new FlowLayout(FlowLayout.RIGHT,2,8));
        end.setOpaque(false);
        if (!api.isEmpty()) {
            JLabel badge = label(api,TEXT);
            badge.setOpaque(true);
            badge.setBackground(LINE);
            badge.setBorder(BorderFactory.createEmptyBorder(2,4,2,4));
            badge.setFont(badge.getFont().deriveFont(10f));
            JPanel headline = surface(new BorderLayout(4,0));
            headline.setOpaque(false);
            headline.add(title);
            headline.add(badge,BorderLayout.EAST);
            info.add(headline,BorderLayout.NORTH);
        }
        if (avd!=null) {
            row.setName(avd.name());
            JLabel size = label(disk.getOrDefault(avd.name(),"—"), MUTED);
            size.setPreferredSize(new Dimension(56,22));
            size.setHorizontalAlignment(SwingConstants.CENTER);
            size.setFont(size.getFont().deriveFont(11f));
            size.setToolTipText("Size on Disk");
            row.putClientProperty("size",size);
            end.add(size);
        }
        JButton primary = live && virtual ?
            icon("icons/stop.svg","Stop",() -> run("Stopping",controller.stopEmulator(serial))) :
            icon("icons/play.svg", live ? "Open in Running Devices":"Start", () -> {
                if (live) controller.openInRunningDevices(serial);
                else launch(avd,false);
            });
        primary.setEnabled(!busy && (live || avd!=null));
        end.add(primary);
        if (avd!=null) {
            JButton edit = icon("icons/avd-edit.svg","Edit",() -> configure(avd,false,avd.device()));
            edit.setEnabled(!busy && !live);
            end.add(edit);
            JButton more = icon("icons/avd-more.svg","More actions",null);
            more.addActionListener(e -> menu(more,avd,live));
            more.setEnabled(!busy);
            end.add(more);
        }
        if (live) {
            var open = new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e)) controller.openInRunningDevices(serial);
                }
            };
            for (var c : List.of(phone,title,sub)) {
                c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                c.addMouseListener(open);
            }
        }
        row.add(end,BorderLayout.EAST);
        row.add(info);
        rows.add(row);
    }

    private void menu(JButton anchor,AvdInfo a,boolean live) {
        JPopupMenu menu = new JPopupMenu();
        if (live) menu.add("Open in Running Devices").addActionListener(e -> controller.openInRunningDevices(a.runningSerial()));
        JMenuItem cold = menu.add("Cold Boot Now");
        cold.setEnabled(!live);
        cold.addActionListener(e -> launch(a,true));
        JMenuItem wipe = menu.add("Wipe Data");
        wipe.setEnabled(!live);
        wipe.addActionListener(e -> {
            if (confirm("Wipe all user data on "+a.name()+"?")) run("Wiping",controller.wipeAvd(a.name()));
        });
        menu.add("Duplicate").addActionListener(e -> configure(a,true,a.device()));
        menu.add("Show on Disk").addActionListener(e -> {
            var sdk = state.sdk();
            run("Opening", CompletableFuture.runAsync(() -> {
                try { Desktop.getDesktop().open(DeviceFiles.directory(sdk,a.name()).toFile()); }
                catch (IOException ex) { throw new java.io.UncheckedIOException(ex); }
            }));
        });
        menu.addSeparator();
        JMenuItem delete = menu.add("Delete");
        delete.setEnabled(!live);
        delete.addActionListener(e -> {
            if (confirm("Delete "+a.name()+" and all its data?")) run("Deleting",controller.deleteAvd(a.name()));
        });
        menu.show(anchor,0,anchor.getHeight());
    }

    private boolean confirm(String message) {
        return JOptionPane.showConfirmDialog(this,message,"Device Manager",JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE)==JOptionPane.YES_OPTION;
    }

    private void launch(AvdInfo a,boolean cold) {
        run("Starting "+a.name(),controller.launchAvd(a.name(),cold,true).thenAccept(id ->
            SwingUtilities.invokeLater(() -> controller.openInRunningDevices(id))));
    }

    private void run(String message,CompletableFuture<?> operation) {
        busy = true;
        generation++;
        render();
        status.setText(message+"…");
        operation.whenComplete((v,err) -> SwingUtilities.invokeLater(() -> {
            busy = false;
            refresh();
            if (err!=null) {
                Throwable cause = err;
                while (cause.getCause()!=null) cause = cause.getCause();
                JOptionPane.showMessageDialog(this,cause.getMessage(),message,JOptionPane.ERROR_MESSAGE);
            }
        }));
    }

    private boolean dialog(String title,String accept,Object... fields) {
        JPanel form = surface(new GridLayout(0,2,12,10));
        form.setBorder(BorderFactory.createEmptyBorder(16,16,16,16));
        for (Object field : fields) form.add(field instanceof String text ? label(text,TEXT) : (Component)field);
        return JOptionPane.showOptionDialog(this,form,title,JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE,null,new String[]{accept,"Cancel"},accept)==0;
    }

    private void pair() {
        JTextField address = new JTextField(18), connect = new JTextField();
        JPasswordField code = new JPasswordField();
        if (!dialog("Pair Wi-Fi","Pair","Pairing IP:port",address,"Pairing code",code,
                "Connect IP:port (optional)",connect)) return;
        var sdk = state.sdk();
        String target = address.getText().strip(), endpoint = connect.getText().strip();
        String pin = new String(code.getPassword());
        run("Pairing",CompletableFuture.runAsync(() -> DeviceFiles.pair(sdk,target,pin,endpoint)));
    }

    private void createDevice() {
        if (state.systemImages().isEmpty()) {
            status.setText("Install an Android SDK system image first.");
            return;
        }
        create.setEnabled(false);
        CompletableFuture.supplyAsync(nativecore.AndroidEmulators::hardwareProfiles)
            .whenComplete((profiles,error) -> SwingUtilities.invokeLater(() -> {
                create.setEnabled(!busy);
                if (error!=null || profiles.isEmpty()) {
                    status.setText("No hardware profiles available. Check SDK command-line tools.");
                    return;
                }
                JComboBox<String> profile = new JComboBox<>(profiles.toArray(String[]::new));
                if (dialog("Create Virtual Device · 1 of 2","Next","Hardware Profile",profile))
                    configure(null,false,(String)profile.getSelectedItem());
            }));
    }

    private void configure(AvdInfo source,boolean duplicate,String profile) {
        var sdk = state.sdk();
        CompletableFuture.supplyAsync(() -> source==null ? java.util.Map.<String,String>of() :
            DeviceFiles.settings(sdk,source.name())).whenComplete((settings,error) -> SwingUtilities.invokeLater(() -> {
            if (error!=null) { status.setText("Cannot read device configuration"); return; }
            boolean edit = source!=null && !duplicate;
            String title = edit ? "Edit Virtual Device" : duplicate ? "Duplicate Virtual Device" : "Create Virtual Device · 2 of 2";
            JTextField name = new JTextField(source==null ? profile : source.name()+(duplicate ? "_copy":""));
            name.setEditable(!edit);
            var images = state.systemImages();
            JComboBox<String> image = new JComboBox<>(images.stream().map(i -> i.api()+" • "+i.tag()+" • "+i.abi()).toArray(String[]::new));
            String pkg = settings.getOrDefault("image.sysdir.1","").replace('\\','/').replaceAll("/+$","").replace('/',';');
            if (source!=null) {
                image.setSelectedIndex(-1);
                for (int i=0;i<images.size();i++) if (images.get(i).pkg().equals(pkg)) image.setSelectedIndex(i);
            }
            image.setEnabled(!edit);
            JSpinner ram = new JSpinner(new SpinnerNumberModel(Math.max(512,source==null?2048:source.ramMb()),512,null,256));
            JTextField storage = new JTextField(settings.getOrDefault("disk.dataPartition.size","6G"));
            storage.setEditable(!edit);
            while (dialog(title,edit ? "Save":"Create","Device name",name,"System Image / API Level",image,
                    "RAM (MB)",ram,"Storage (e.g. 6G)",storage)) {
                String id = name.getText().strip(), capacity = storage.getText().strip();
                if (!edit && (!id.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*") || !capacity.matches("[1-9][0-9]*[KMG]?")
                        || image.getSelectedIndex()<0 || state.avds().stream().anyMatch(a -> a.name().equalsIgnoreCase(id)))) {
                    JOptionPane.showMessageDialog(this,"Choose an installed image, a unique device ID without spaces and a valid storage size.");
                    continue;
                }
                int memory = (Integer)ram.getValue();
                CompletableFuture<Void> op = edit ? CompletableFuture.completedFuture(null) :
                    controller.createAvd(id,images.get(image.getSelectedIndex()).pkg(),profile);
                run(title,op.thenRunAsync(() -> DeviceFiles.configure(sdk,id,memory,edit ? null:capacity)));
                return;
            }
        }));
    }
}
