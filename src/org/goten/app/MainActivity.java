package org.goten.app;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.SharedPreferences;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.InputFilter;
import android.view.*;
import android.widget.*;
import java.security.SecureRandom;
import java.util.*;

public final class MainActivity extends Activity {
    private static final int NAVY = 0xff111827;
    private static final int PANEL = 0xff1c283b;
    private static final int ORANGE = 0xffff974d;
    private static final int WHITE = 0xfff8f5ef;
    private static final int MUTED = 0xffb6c1d1;
    private static final UUID SERVICE = uuid("aaee");
    private static final UUID STATUS = uuid("2b18");
    private static final UUID TX = uuid("b20a");
    private static final UUID RX = uuid("b20b");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int PROFILE_SEQUENCE = 1;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> seen = new HashSet<>();
    private SharedPreferences profile;
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt connection;
    private TextView state;
    private LinearLayout results;
    private Button scanButton;
    private boolean scanning;
    private final V1Protocol protocol = new V1Protocol();
    private final ArrayDeque<byte[]> outgoing = new ArrayDeque<>();
    private BluetoothGattCharacteristic radioTx;
    private boolean registered;
    private int messageSequence = PROFILE_SEQUENCE;
    private int messageCounter = new SecureRandom().nextInt(65536);
    private int pendingSend;
    private static final String OPEN_CHAT = "org.goten.app.OPEN_CHAT";
    private Runnable refreshConversation;
    private android.app.Dialog openThread;
    private int openThreadMode;
    private long openThreadDestination;
    private boolean frameWriteInProgress;
    private boolean statusSubscribed;
    private boolean inboxSignaled;
    private static final int PHOTO_REQUEST = 10;
    private static final int PHOTO_PART = 64;
    private static final int FAST_PHOTO_PACKETS = 20;
    private static final int DETAIL_PHOTO_PACKETS = 30;
    private static final int LEGACY_PHOTO_PACKETS = 50;
    private static final int DETAIL_PHOTO_EDGE = 96;
    private static final String PHOTO_PACKET = "GTI:";
    private static final String PHOTO_MESSAGE = "GTIMG:";
    private final Map<String, String[]> incomingPhotos = new java.util.LinkedHashMap<>();
    private static final String VOICE_PACKET = "GTV:";
    private static final String VOICE_MESSAGE = "GTVOICE:";
    private static final int VOICE_PACKETS = 20;
    private static final int VOICE_PART = 68;
    private static final int LEGACY_VOICE_PACKETS = 32;
    private VoiceCodec.Recording voiceRecording;
    private Button activeVoiceControl;
    private android.media.AudioTrack voicePlayback;
    private boolean sendingVoice;
    private long photoRecipient;
    private String photoKey = "";
    private final ArrayDeque<String> photoParts = new ArrayDeque<>();
    private boolean photoPartSending;
    private int photoPartCount;
    private String photoHistoryId;
    private final Runnable sendPhotoPart = this::sendNextPhotoPart;

    private byte[] pendingMessagePayload;
    private int busySendRetries;
    private boolean pendingPeriodicLocation;
    private boolean waitingBusyRetry;
    private final Runnable retryBusySend = () -> {
        waitingBusyRetry = false;
        if (connection != null && pendingSend != 0 && pendingMessagePayload != null) {
            queueFrame(connection, V1Protocol.frame(V1Protocol.SEND_MESSAGE, pendingSend, pendingMessagePayload));
            armSendTimeout(30000);
        }
    };
    private final Runnable writeCallbackTimeout = () -> {
        if (frameWriteInProgress) fail("Bluetooth write timed out.");
    };
    private boolean firmwareReadInProgress;
    private boolean firmwareReadPending;
    private int writeStartRetries;
    private final Runnable retryWriteStart = () -> {
        if (connection != null) writeNext(connection);
    };
    private final Runnable firmwareReadTimeout = () -> {
        firmwareReadInProgress = false;
        if (connection != null) writeNext(connection);
    };
    private boolean inForeground;
    private TextView connectionHeader;
    private TextView pageTitle;
    private boolean monitorStarted;
    private BluetoothDevice retryDevice;
    private int retries;
    private String stage = "Bluetooth connection";
    private LinearLayout peopleRows;
    private EditText contactSearch;
    private long locationInterval = 120000;
    private LinearLayout nearbyRows;
    private static final String NEARBY_PING = "GoTen nearby ping";
    private final Runnable reconnect = () -> {
        if (!isDestroyed() && retryDevice != null && adapter.isEnabled()) connectAttempt(retryDevice);
    };
    private static final UUID DEVICE_INFORMATION = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb");
    private static final UUID FIRMWARE_REVISION = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb");
    private TextView firmwareLabel;
    private boolean repeating;
    private long repeatRecipient;
    private String beaconText;
    private Button repeatButton;
    private final Runnable repeatSend = this::sendRepeatedUpdate;

    @Override protected void onResume() {
        super.onResume();
        inForeground = true;
        updateConnectionStatus();
    }

    @Override protected void onPause() {
        cancelVoiceRecording();
        stopVoicePlayback();
        inForeground = false;
        super.onPause();
    }
    private String pendingMessageId;
    private static final String REQUEST_RECEIPT = "GT1:";
    private static final String RECEIPT = "GTACK:";
    private static final class PendingReceipt {
        final long peer;
        final String id;
        final String key;
        final long expiresAt = SystemClock.elapsedRealtime() + 120000;

        PendingReceipt(long peer, String id, String key) {
            this.peer = peer;
            this.id = id;
            this.key = key;
        }
    }

    private final ArrayDeque<PendingReceipt> receiptsToSend = new ArrayDeque<>();
    private static final String GROUP_INVITE = "Join my GoTen group. Group GID ";
    private static final class GroupInvitation {
        final long peer;
        final String id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        final long createdAt = System.currentTimeMillis();
        int attempts;

        GroupInvitation(long peer) {
            this.peer = peer;
        }
    }

    private final ArrayDeque<GroupInvitation> groupInvites = new ArrayDeque<>();
    private GroupInvitation activeGroupInvite;
    private Set<String> pendingGroupMembers;
    private int groupOpcode;
    private String groupAddress;
    private int inboxSequence;
    private int inboxOpcode;
    private int radioCharge = -1;
    private long nextBatteryRead;
    private LinearLayout inbox;
    private LinearLayout globalInbox;
    private Button tripButton;
    private String activeTrip;
    private org.json.JSONArray tripPoints;
    private final android.location.LocationListener tripListener = new android.location.LocationListener() {
        @Override public void onLocationChanged(Location fix) {
            if (activeTrip == null) return;
            tripPoints.put(new org.json.JSONArray().put(Double.toString(fix.getLatitude()))
                    .put(Double.toString(fix.getLongitude())).put(fix.getTime())
                    .put(fix.hasAltitude() ? Double.toString(fix.getAltitude()) : org.json.JSONObject.NULL));
            getSharedPreferences("trips", MODE_PRIVATE).edit()
                    .putString(activeTrip, tripPoints.toString()).apply();
        }

        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onProviderDisabled(String provider) { stopTrip(); }
    };
    private final ArrayDeque<V1Protocol.Incoming> receivedMessages = new ArrayDeque<>();
    private static final String PIN_PREFIX = "GoTen GPS ";
    private final Runnable pollInbox = () -> {
        if (registered && pendingSend == 0 && inboxSequence == 0) {
            long now = android.os.SystemClock.elapsedRealtime();
            int command = V1Protocol.READ_MESSAGE;
            if (!inboxSignaled && now >= nextBatteryRead) {
                nextBatteryRead = now + 60000;
                command = V1Protocol.SYSTEM_INFO;
            }
            inboxCommand(command);
        }
    };
    private final Runnable inboxTimeout = () -> {
        inboxSequence = 0;
        scheduleInbox();
    };
    private final Runnable sendTimeout = () -> {
        pendingSend = 0;
        updateOutgoing("No radio reply");
        if (photoPartSending) finishPhoto("Transfer stopped: no radio reply");
        pendingMessagePayload = null;
        pendingPeriodicLocation = false;
        groupOpcode = 0;
        pendingGroupMembers = null;
        state.setText("Radio did not confirm the send.");
        scheduleInbox();
    };

    private void armSendTimeout(long timeout) {
        handler.removeCallbacks(sendTimeout);
        handler.postDelayed(sendTimeout, timeout);
    }

    private static UUID uuid(String id) {
        return UUID.fromString("f0ab" + id + "-ebfa-f96f-28da-076c35a521db");
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        profile = getSharedPreferences("identity", MODE_PRIVATE);
        adapter = getSystemService(BluetoothManager.class).getAdapter();
        show();
        if (openNotificationChat(getIntent())) return;
        if (!getPreferences(MODE_PRIVATE).getBoolean("setup_seen", false)) handler.post(this::showSetupGuide);
    }

    private void show() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(NAVY);
        LinearLayout body = column();
        LinearLayout screen = column();
        screen.setBackgroundColor(NAVY);
        screen.setPadding(dp(16), dp(16), dp(16), dp(12));
        if (Build.VERSION.SDK_INT >= 30) {
            screen.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                view.setPadding(dp(16) + bars.left, dp(16) + bars.top,
                    dp(16) + bars.right, dp(12) + bars.bottom);
                return insets;
            });
        }
        scroll.addView(body);
        setContentView(screen);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title = label("GoTen", 23, ORANGE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        connectionHeader = label("Disconnected", 12, MUTED);
        connectionHeader.setGravity(android.view.Gravity.CENTER);
        connectionHeader.setPadding(dp(12), 0, dp(12), 0);
        connectionHeader.setMinimumHeight(dp(48));
        connectionHeader.setBackground(rounded(PANEL, 16));
        header.addView(connectionHeader);
        screen.addView(header);
        sharingBanner = newSharingBanner();
        screen.addView(sharingBanner);
        refreshSharingBanners();
        pageTitle = label("Chats", 32, WHITE);
        pageTitle.setTypeface(Typeface.DEFAULT_BOLD);
        screen.addView(pageTitle);
        screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout navigation = new LinearLayout(this);
        navigation.setPadding(dp(4), dp(5), dp(4), dp(4));
        navigation.setBackground(rounded(PANEL, 16));
        screen.addView(navigation);
        LinearLayout card = card(body);
        String gid = profile.getString("gid", "");
        card.addView(label("Choose a screen name to start", 17, WHITE));
        card.addView(action("Create profile", () -> editProfile(card)));
        LinearLayout radio = card(body);
        radio.addView(sectionLabel("goTenna v1", "field_signal"));
        state = label("Extend your v1 antenna, then scan.", 16, MUTED);
        radio.addView(state);
        scanButton = button("Scan for goTenna v1");
        scanButton.setEnabled(!gid.isEmpty());
        scanButton.setOnClickListener(view -> scan());
        radio.addView(scanButton);
        results = column();
        radio.addView(results);
        firmwareLabel = label("Firmware version unavailable", 14, MUTED);
        radio.addView(firmwareLabel);
        Button compose = button("New message");
        compose.setOnClickListener(view -> composeMessage());

        LinearLayout messages = card(body);
        messages.addView(compose);
        messages.addView(secondaryAction("Chat options", () -> options("Chats",
                action("Outgoing history", this::showOutgoing), action("Create group", () -> chooseGroupMembers(null)), action("Manage radio groups", this::manageGroups),
                action("Notifications and sound", this::configureMessageAlerts),
                action("Blocked senders", this::showBlocked))));

        Button setup = button("Setup guide");
        setup.setOnClickListener(view -> showSetupGuide());

        Button disconnect = button("Disconnect radio");
        disconnect.setOnClickListener(view -> {
            stopScan();
            closeConnection();
            state.setText("Radio disconnected. Scan to connect again.");
        });
        radio.addView(disconnect);
        styleButton(disconnect, false);
        android.widget.Switch keepConnected = new android.widget.Switch(this);
        keepConnected.setText("Always Connected");
        keepConnected.setTextColor(WHITE);
        keepConnected.setChecked(alwaysConnected());
        keepConnected.setOnCheckedChangeListener((view, checked) -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("always_connected", checked).apply();
            if (!checked) {
                handler.removeCallbacks(reconnect);
                stopService(new Intent(this, RadioMonitor.class));
                monitorStarted = false;
            }
            updateConnectionStatus();
        });
        radio.addView(keepConnected);
        Button help = button("Help, privacy & about");
        help.setOnClickListener(view -> showHelp());

        inbox = column();
        messages.addView(label("Conversations", 16, MUTED));
        messages.addView(inbox);
        LinearLayout global = card(body);
        global.addView(label("Radio channels", 16, MUTED));
        global.addView(channelButton("Shout", V1Protocol.SHOUT, 0));
        global.addView(channelButton("Emergency", V1Protocol.EMERGENCY, 0));
        global.addView(secondaryAction("Global", () -> globalInbox.setVisibility(
                globalInbox.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE)));
        globalInbox = column();
        global.addView(globalInbox);
        globalInbox.setVisibility(View.GONE);

        radio.addView(secondaryAction("Settings & help", () -> options("Settings & help",
                action("Profile", () -> editProfile(card)), action("Check for updates", this::checkForUpdates), setup, help)));
        restoreMessages();
        renderInbox();
        LinearLayout location = card(body);
        location.addView(sectionLabel("Offline map", "offline_pin"));
        Button locate = button("Get GPS coordinates");
        locate.setOnClickListener(view -> locate());

        Button importMap = button("Import offline map (.mbtiles)");
        importMap.setOnClickListener(view -> {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                    .addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(picker, 3);
        });
        Button importVector = button("Import offline map (.map)");
        importVector.setOnClickListener(view -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                        .addCategory(Intent.CATEGORY_OPENABLE), 6));
        Button download = button("Download offline map");
        download.setOnClickListener(view -> enterMapUrl());
        Button regions = button("Download maps");
        regions.setOnClickListener(view -> showUsMapPacks());

        Button browseMap = button("Open offline map");
        browseMap.setOnClickListener(view -> showOfflineMap(new Coordinates(39.5, -98.35), null, true));
        location.addView(browseMap);
        styleButton(locate, false);
        location.addView(locate);
        styleButton(regions, false);
        location.addView(regions);
        Button searchMap = button("Find a U.S. place offline");
        searchMap.setOnClickListener(view -> searchPlaces());

        mapStatus = label("Overview included. Download a state for more detail.", 14, MUTED);
        location.addView(mapStatus);
        Button savedPins = button("Saved pins");
        savedPins.setOnClickListener(view -> showSavedPins());

        tripButton = button("Start recording trip");
        tripButton.setOnClickListener(view -> {
            if (activeTrip == null) startTrip();
            else stopTrip();
        });
        Button trips = button("Saved trips");
        trips.setOnClickListener(view -> showTrips());
        repeatButton = button("Periodic sharing or beacon");
        repeatButton.setOnClickListener(view -> {
            if (repeating) stopRepeating();
            else configureRepeating();
        });
        Button mapOptions = secondaryAction("Location tools", () -> options("Map & location tools",
                searchMap, savedPins, tripButton, trips, repeatButton,
                action("Terrain shading", this::showTerrainSettings), importVector, importMap, download));
        location.addView(mapOptions);
        LinearLayout contacts = card(body);
        contacts.addView(label("Contacts", 21, WHITE));
        LinearLayout contactRows = column();
        peopleRows = contactRows;
        contactSearch = new EditText(this);
        contactSearch.setSingleLine(true);
        contactSearch.setHint("Search contacts");
        contactSearch.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                renderContactRows(contactRows);
            }
            @Override public void afterTextChanged(android.text.Editable text) {}
        });
        contacts.addView(contactSearch);
        contacts.addView(contactRows);
        showContacts(contactRows);
        Button add = button("Add contact");
        add.setOnClickListener(view -> editContact(contactRows, "", ""));

        Button importContact = button("Copy name from phone contacts");
        importContact.setOnClickListener(view -> {
            try {
                startActivityForResult(new Intent(Intent.ACTION_PICK,
                        android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI), 8);
            } catch (android.content.ActivityNotFoundException unavailable) {
                Toast.makeText(this, "No phone contact picker is available.", Toast.LENGTH_LONG).show();
            }
        });
        contacts.addView(action("Add contact", () -> options("Add contact", add, importContact)), 0);
        Button ping = button("Send nearby ping");
        ping.setOnClickListener(view -> new android.app.AlertDialog.Builder(this).setTitle("Send nearby ping?")
                .setMessage("Broadcast your screen name and radio ID so nearby GoTen users can add you.")
                .setPositiveButton("Send", (dialog, which) -> {
                    submitSend(() -> {
                        transmit(V1Protocol.SHOUT, 0, NEARBY_PING);
                        Toast.makeText(this, "Sending nearby ping.", Toast.LENGTH_SHORT).show();
                    });
                }).setNegativeButton("Cancel", null).show());
        LinearLayout nearby = card(body);
        nearby.addView(label("Nearby", 21, WHITE));
        nearby.addView(ping);

        nearbyRows = column();
        nearby.addView(nearbyRows);
        List<V1Protocol.Incoming> history = new ArrayList<>(receivedMessages);
        Collections.reverse(history);
        for (V1Protocol.Incoming message : history) rememberNearbyPing(message);
        renderNearby();
        View[][] pages = {{messages, global}, {location}, {contacts, nearby}, {radio}};
        String[] names = {"Chats", "Maps", "People", "Radio"};
        Button[] tabs = new Button[names.length];
        for (int i = 0; i < names.length; i++) {
            final int page = i;
            tabs[i] = button(names[i]);
            tabs[i].setMinWidth(0);
            tabs[i].setMinimumWidth(0);
            tabs[i].setPadding(0, 0, 0, 0);
            navigation.addView(tabs[i], new LinearLayout.LayoutParams(0, dp(52), 1));
            tabs[i].setOnClickListener(view -> {
                showPage(pages, tabs, page);
                scroll.smoothScrollTo(0, 0);
            });
        }
        showPage(pages, tabs, gid.isEmpty() ? 3 : 0);
        card.setVisibility(gid.isEmpty() ? View.VISIBLE : View.GONE);
        connectionHeader.setOnClickListener(view -> tabs[3].performClick());
        body.setFocusableInTouchMode(true);
        body.requestFocus();
    }

    private Button action(String title, Runnable callback) {
        Button button = button(title);
        button.setOnClickListener(view -> callback.run());
        return button;
    }

    private Button secondaryAction(String title, Runnable callback) {
        Button button = action(title, callback);
        styleButton(button, false);
        return button;
    }

    private void options(String title, Button... actions) {
        String[] labels = new String[actions.length];
        for (int i = 0; i < actions.length; i++) labels[i] = actions[i].getText().toString();
        new android.app.AlertDialog.Builder(this).setTitle(title)
                .setItems(labels, (dialog, choice) -> actions[choice].performClick()).show();
    }

    private void editProfile(View onboarding) {
        String gid = profile.getString("gid", "");
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Screen name");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        name.setText(profile.getString("name", ""));
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Profile")
                .setMessage(gid.isEmpty() ? "GoTen creates your radio ID on this phone." : "GID " + gid)
                .setView(name).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String nick = name.getText().toString().trim();
                    if (nick.isEmpty()) {
                        name.setError("Enter a screen name");
                        return;
                    }
                    profile.edit().putString("name", nick)
                            .putString("gid", gid.isEmpty() ? randomGid() : gid).apply();
                    scanButton.setEnabled(true);
                    onboarding.setVisibility(View.GONE);
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private void showPage(View[][] pages, Button[] tabs, int selected) {
        pageTitle.setText(tabs[selected].getText());
        for (int i = 0; i < pages.length; i++) {
            for (View panel : pages[i]) panel.setVisibility(i == selected ? View.VISIBLE : View.GONE);
            boolean active = i == selected;
            tabs[i].setSelected(active);
            tabs[i].setTextColor(active ? ORANGE : MUTED);
            tabs[i].setBackground(rounded(active ? 0xff2b3a50 : PANEL, 13));
        }
    }

    private void showSetupGuide() {
        getPreferences(MODE_PRIVATE).edit().putBoolean("setup_seen", true).apply();
        new android.app.AlertDialog.Builder(this).setTitle("Set up GoTen")
                .setItems(new String[]{"Allow nearby radio access", "Allow notifications", "Set battery to Unrestricted"},
                        (dialog, choice) -> {
                            if (choice == 0) requestPermissions(Build.VERSION.SDK_INT >= 31
                                    ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                                    : new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 7);
                            else if (choice == 1) configureMessageAlerts();
                            else new android.app.AlertDialog.Builder(this).setTitle("Background battery use")
                                    .setMessage("Open Battery and choose Unrestricted if available. On Samsung, also remove GoTen from Sleeping apps and Deep sleeping apps if listed.")
                                    .setPositiveButton("Open app settings", (prompt, which) -> startActivity(
                                            new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.fromParts("package", getPackageName(), null))))
                                    .setNegativeButton("Later", null).show();
                        }).setPositiveButton("Done", null).show();
    }

    private static String randomGid() {
        SecureRandom random = new SecureRandom();
        StringBuilder id = new StringBuilder("9");
        for (int digit = 0; digit < 13; digit++) id.append(random.nextInt(10));
        return id.toString();
    }

    private SharedPreferences addressBook() {
        return getSharedPreferences("contacts", MODE_PRIVATE);
    }

    private void manageGroups() {
        SharedPreferences groups = getSharedPreferences("groups", MODE_PRIVATE);
        LinearLayout fields = column();
        fields.setPadding(dp(20), 0, dp(20), 0);
        Set<String> saved = new TreeSet<>(groups.getAll().keySet());
        if (!saved.isEmpty()) fields.addView(label("Saved GIDs\n" + android.text.TextUtils.join("\n", saved), 16, WHITE));
        EditText address = new EditText(this);
        address.setHint("Group GID");
        address.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        fields.addView(address);
        fields.addView(action("Create group", () -> chooseGroupMembers(null)));
        Button invite = button("Invite by direct message");
        fields.addView(invite);
        Button roster = button("Edit group members");
        fields.addView(roster);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Radio groups").setView(fields).setPositiveButton("Join", null)
                .setNeutralButton("Leave", null).setNegativeButton("Cancel", null).show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(
                view -> changeGroup(dialog, address, true));
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(
                view -> changeGroup(dialog, address, false));
        invite.setOnClickListener(view -> {
            String gid = address.getText().toString().trim();
            if (!groups.contains(gid)) {
                address.setError("Join this group before inviting someone");
                return;
            }
            dialog.dismiss();
            chooseGroupMembers(gid);
        });
        roster.setOnClickListener(view -> {
            if (saved.isEmpty()) {
                Toast.makeText(this, "Create or join a group first.", Toast.LENGTH_SHORT).show();
                return;
            }
            String[] addresses = saved.toArray(new String[0]);
            String[] labels = new String[addresses.length];
            for (int i = 0; i < addresses.length; i++) labels[i] = "Group " + addresses[i];
            new android.app.AlertDialog.Builder(this).setTitle("Choose a group")
                    .setItems(labels, (picker, which) -> chooseGroupMembers(addresses[which]))
                    .setNegativeButton("Cancel", null).show();
        });
    }

    private SharedPreferences groupRosters() {
        return getSharedPreferences("group_receipt_members", MODE_PRIVATE);
    }

    private static final int MAX_GROUP_MEMBERS = 6;

    private void chooseGroupMembers(String group) {
        boolean creating = group == null;
        Map<String, ?> contacts = addressBook().getAll();
        List<String> gids = new ArrayList<>(contacts.keySet());
        gids.remove(profile.getString("gid", ""));
        Collections.sort(gids, (left, right) -> contacts.get(left).toString()
                .compareToIgnoreCase(contacts.get(right).toString()));
        Set<String> existing = creating ? Collections.emptySet()
                : groupRosters().getStringSet(group, Collections.emptySet());
        Set<String> selected = new HashSet<>(existing);
        selected.retainAll(gids);
        String[] names = new String[gids.size()];
        boolean[] checked = new boolean[gids.size()];
        for (int i = 0; i < gids.size(); i++) {
            names[i] = contacts.get(gids.get(i)) + " (" + gids.get(i) + ")";
            checked[i] = selected.contains(gids.get(i));
        }
        if (gids.isEmpty()) {
            Toast.makeText(this, "Add the group members to People first.", Toast.LENGTH_LONG).show();
            return;
        }
        android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(this)
                .setTitle(creating ? "Create group" : "Group members")
                .setMultiChoiceItems(names, checked, (dialog, which, on) -> {
                    String gid = gids.get(which);
                    if (on && !existing.contains(gid) && selected.size() >= MAX_GROUP_MEMBERS - 1) {
                        ((android.app.AlertDialog) dialog).getListView().setItemChecked(which, false);
                        Toast.makeText(this, "Groups can have up to six people, including you.",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (on) selected.add(gid); else selected.remove(gid);
                }).setPositiveButton(creating ? "Create & invite" : "Save & invite", null)
                .setNegativeButton("Cancel", null);
        if (!creating) builder.setNeutralButton("Invite again", null);
        android.app.AlertDialog picker = builder.show();
        if (!creating) picker.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            if (selected.isEmpty()) {
                Toast.makeText(this, "Select contacts to invite again.", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!radioReadyForGroup()) {
                Toast.makeText(this, "Connect a radio or wait for the current command.", Toast.LENGTH_LONG).show();
                return;
            }
            if (!existing.containsAll(selected)) {
                Toast.makeText(this, "Use Save & invite to add new members.", Toast.LENGTH_SHORT).show();
                return;
            }
            queueGroupInvites(group, selected);
            Toast.makeText(this, "Invitations queued.", Toast.LENGTH_SHORT).show();
            picker.dismiss();
        });
        picker.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (creating && selected.isEmpty()) {
                Toast.makeText(this, "Choose at least one contact.", Toast.LENGTH_SHORT).show();
                return;
            }
            Set<String> newMembers = new HashSet<>(selected);
            newMembers.removeAll(existing);
            if (!newMembers.isEmpty() && selected.size() >= MAX_GROUP_MEMBERS) {
                Toast.makeText(this, "Groups can have up to six people, including you.",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            if ((creating || !newMembers.isEmpty()) && !radioReadyForGroup()) {
                Toast.makeText(this, "Connect a radio or wait for the current command.", Toast.LENGTH_LONG).show();
                return;
            }
            if (creating) {
                SecureRandom random = new SecureRandom();
                StringBuilder gid = new StringBuilder("8");
                for (int i = 0; i < 13; i++) gid.append(random.nextInt(10));
                pendingGroupMembers = selected;
                changeGroup(Long.parseLong(gid.toString()), true);
            } else if (!selected.containsAll(existing) && groupKeys().contains(group)) {
                Toast.makeText(this, "Create a new group to exclude a member who already has its key.",
                        Toast.LENGTH_LONG).show();
                return;
            } else if (!selected.containsAll(existing)) {
                new android.app.AlertDialog.Builder(this).setTitle("Remove from saved members?")
                        .setMessage("GoTen stops tracking delivery for removed contacts. Their radios can still receive group messages until they leave the group.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save changes", (confirmation, which) -> {
                            if (!newMembers.isEmpty() && !radioReadyForGroup()) {
                                Toast.makeText(this, "Connect a radio or wait for the current command.",
                                        Toast.LENGTH_LONG).show();
                                return;
                            }
                            groupRosters().edit().putStringSet(group, selected).apply();
                            queueGroupInvites(group, newMembers);
                            picker.dismiss();
                        }).show();
                return;
            } else {
                groupRosters().edit().putStringSet(group, selected).apply();
                queueGroupInvites(group, newMembers);
            }
            picker.dismiss();
        });
    }

    private void changeGroup(android.app.AlertDialog dialog, EditText input, boolean join) {
        if (!radioReadyForGroup()) {
            input.setError("Connect a radio or wait for the current command");
            return;
        }
        try {
            changeGroup(Long.parseLong(input.getText().toString().trim()), join);
        } catch (IllegalArgumentException invalid) {
            input.setError("Enter a valid group GID");
            return;
        }
        dialog.dismiss();
    }

    private boolean radioReadyForGroup() {
        return registered && pendingSend == 0 && inboxSequence == 0 && groupInvites.isEmpty();
    }

    private void changeGroup(long gid, boolean join) {
        byte[] data = V1Protocol.identity(gid, 0x3fff);
        data[0] = V1Protocol.GROUP;
        groupAddress = Long.toString(gid);
        groupOpcode = join ? V1Protocol.SET_GID : 0x0d;
        pendingSend = nextSequence();
        handler.postDelayed(sendTimeout, 12000);
        queueFrame(connection, V1Protocol.frame(groupOpcode, pendingSend,
                join ? data : Arrays.copyOf(data, 9)));
    }

    private String inviteGroup;
    private long inviteDeadline;
    private static final String KEY_REQUEST = "GTK1:";
    private static final String KEY_RESPONSE = "GTK2:";
    private static final String SECURE_INVITE = "GTGI:";
    private final Map<Long, Long> requestedKeys = new HashMap<>();
    private final Set<Long> keyReplies = new LinkedHashSet<>();
    private final Map<Long, String> waitingTexts = new LinkedHashMap<>();

    private void holdPrivateText(long peer, String body, String id, long createdAt) {
        if (waitingTexts.containsKey(peer) || waitingTexts.size() >= 24) {
            throw new IllegalArgumentException("An earlier message is waiting for encryption.");
        }
        String local = profile.getString("gid", "");
        String wire = protectDirect(peer, REQUEST_RECEIPT + id + ":" + body, PrivateMessages.newKey());
        V1Protocol.textMessage(V1Protocol.DIRECT, peer, Long.parseLong(local), profile.getString("name", ""),
                wire, 0, 0, 0x3fff);
        org.json.JSONArray row = new org.json.JSONArray().put(peer).put(body)
                .put("Setting up encryption").put(createdAt).put(V1Protocol.DIRECT);
        outgoingHistory().edit().putString(id, row.toString()).apply();
        waitingTexts.put(peer, id);
        beginKeySetup(peer);
        if (pendingSend == 0) scheduleInbox();
        handler.postDelayed(() -> {
            if (id.equals(waitingTexts.get(peer))) {
                waitingTexts.remove(peer);
                org.json.JSONArray waiting = outgoingRow(id);
                if (waiting != null) setOutgoingStatus(id, waiting, "Encryption setup timed out");
            }
        }, 75000);
        renderInbox();
    }

    private SharedPreferences groupKeys() {
        return getSharedPreferences("group_keys", MODE_PRIVATE);
    }

    private String groupKey(long gid) {
        return groupKeys().getString(Long.toString(gid), "");
    }

    private void beginKeySetup(long peer) {
        if (peer <= 0 || peer > 0xffffffffffffL || !privateKey(peer).isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        requestedKeys.entrySet().removeIf(entry -> now - entry.getValue() > 60000);
        if (requestedKeys.containsKey(peer) || requestedKeys.size() >= 24) return;
        if (sendKeyPacket(peer, KEY_REQUEST)) requestedKeys.put(peer, now);
    }

    private SharedPreferences exchangeIdentity() throws java.security.GeneralSecurityException {
        SharedPreferences identity = getSharedPreferences("exchange_identity", MODE_PRIVATE);
        if (!identity.contains("private")) {
            java.security.KeyPair pair = PrivateMessages.makeIdentity();
            if (!identity.edit().putString("private", PrivateMessages.encodeKey(pair.getPrivate()))
                    .putString("public", PrivateMessages.encodeKey(pair.getPublic())).commit()) {
                throw new java.security.GeneralSecurityException("Could not save identity");
            }
        }
        return identity;
    }

    private boolean sendKeyPacket(long peer, String prefix) {
        if (!registered || connection == null || pendingSend != 0 || inboxSequence != 0
                || photoHistoryId != null) return false;
        try {
            String body = prefix + exchangeIdentity().getString("public", "");
            long local = Long.parseLong(profile.getString("gid", "0"));
            byte[] payload = V1Protocol.textMessage(V1Protocol.DIRECT, peer, local, "", body,
                    (int) (System.currentTimeMillis() / 1000), ++messageCounter, 0x3fff);
            pendingSend = nextSequence();
            handler.postDelayed(sendTimeout, 12000);
            queueFrame(connection, V1Protocol.frame(V1Protocol.SEND_MESSAGE, pendingSend, payload));
            return true;
        } catch (java.security.GeneralSecurityException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private void receiveKeyPacket(long peer, String text, boolean offer) {
        long local = Long.parseLong(profile.getString("gid", "0"));
        if (peer <= 0 || peer > 0xffffffffffffL || peer == local
                || !offer && !requestedKeys.containsKey(peer)) return;
        String publicKey = text.substring(KEY_REQUEST.length());
        if (!publicKey.matches("[A-Za-z0-9_-]{80,150}")) return;
        try {
            String derived = PrivateMessages.agree(exchangeIdentity().getString("private", ""),
                    publicKey, local, peer);
            String existing = privateKey(peer);
            if (!existing.isEmpty() && !existing.equals(derived)) return;
            if (existing.isEmpty() && !getSharedPreferences("private_keys", MODE_PRIVATE).edit()
                    .putString(Long.toString(peer), derived).commit()) return;
            if (offer && keyReplies.size() < 24) keyReplies.add(peer);
            if (!offer && requestedKeys.remove(peer) != null) {
                Toast.makeText(this, "Encryption ready.", Toast.LENGTH_SHORT).show();
            }
        } catch (java.security.GeneralSecurityException | IllegalArgumentException invalid) {
            // Ignore malformed or unsupported keys.
        }
    }

    private void queueGroupInvites(String group, Set<String> members) {
        if (members.isEmpty()) return;
        if (!groupKeys().contains(group)) {
            if (!groupKeys().edit().putString(group, PrivateMessages.newKey())
                    .putString("owner:" + group, profile.getString("gid", "")).commit()) return;
        }
        if (!profile.getString("gid", "").equals(groupKeys().getString("owner:" + group, ""))) {
            Toast.makeText(this, "Only the group organizer can invite members.", Toast.LENGTH_LONG).show();
            return;
        }
        inviteGroup = group;
        inviteDeadline = SystemClock.elapsedRealtime() + 120000;
        for (String member : members) groupInvites.add(new GroupInvitation(Long.parseLong(member)));
        scheduleInbox();
    }

    private void composeMessage() {
        composeMessage("");
    }

    private void composeMessage(String draft) {
        composeMessage(draft, "");
    }

    private void composeMessage(String draft, String targetGid) {
        composeMessage(draft, targetGid, V1Protocol.DIRECT);
    }

    private void composeMessage(String draft, String targetGid, int routeMode) {
        LinearLayout fields = column();
        fields.setPadding(dp(20), 0, dp(20), 0);
        Spinner mode = new Spinner(this);
        mode.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"Direct", "Group", "Shout", "Emergency broadcast"}));
        mode.setSelection(routeMode);
        fields.addView(mode);
        Map<String, ?> contacts = addressBook().getAll();
        List<String> gids = new ArrayList<>(contacts.keySet());
        gids.remove(profile.getString("gid", ""));
        Collections.sort(gids, (left, right) -> {
            int order = contacts.get(left).toString().compareToIgnoreCase(contacts.get(right).toString());
            return order == 0 ? left.compareTo(right) : order;
        });
        List<String> choices = new ArrayList<>();
        choices.add(gids.isEmpty() ? "No saved contacts" : "Choose a saved contact");
        for (String gid : gids) choices.add(contacts.get(gid).toString());
        if (routeMode == V1Protocol.DIRECT && !targetGid.isEmpty() && !gids.contains(targetGid)) {
            gids.add(targetGid);
            choices.add("Sender from this conversation");
        }
        Spinner contact = new Spinner(this);
        contact.setContentDescription("Message recipient");
        contact.setMinimumHeight(dp(48));
        contact.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, choices));
        contact.setSelection(routeMode == V1Protocol.DIRECT ? gids.indexOf(targetGid) + 1 : 0);
        fields.addView(contact);

        List<String> groups = new ArrayList<>(new TreeSet<>(
                getSharedPreferences("groups", MODE_PRIVATE).getAll().keySet()));
        if (routeMode == V1Protocol.GROUP && !targetGid.isEmpty() && !groups.contains(targetGid)) {
            groups.add(targetGid);
        }
        List<String> groupChoices = new ArrayList<>();
        groupChoices.add(groups.isEmpty() ? "No joined groups" : "Choose a group");
        for (String gid : groups) groupChoices.add("Group " + gid);
        Spinner group = new Spinner(this);
        group.setContentDescription("Message group");
        group.setMinimumHeight(dp(48));
        group.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, groupChoices));
        group.setSelection(routeMode == V1Protocol.GROUP ? groups.indexOf(targetGid) + 1 : 0);
        fields.addView(group);

        Runnable showRecipientFields = () -> {
            int route = mode.getSelectedItemPosition();
            contact.setVisibility(route == V1Protocol.DIRECT ? View.VISIBLE : View.GONE);
            group.setVisibility(route == V1Protocol.GROUP ? View.VISIBLE : View.GONE);
        };
        mode.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent,
                    View row, int position, long id) { showRecipientFields.run(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        showRecipientFields.run();
        EditText message = new EditText(this);
        message.setHint("Message");
        message.setText(draft);
        fields.addView(message);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Compose message").setView(fields)
                .setPositiveButton("Send", null).setNegativeButton("Cancel", null).show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int route = mode.getSelectedItemPosition();
            long to = 0;
            if (route == V1Protocol.DIRECT || route == V1Protocol.GROUP) {
                boolean direct = route == V1Protocol.DIRECT;
                Spinner picker = direct ? contact : group;
                List<String> destinations = direct ? gids : groups;
                int selected = picker.getSelectedItemPosition();
                if (selected <= 0) {
                    String prompt = direct ? "Add a contact in People first."
                            : "Join a group from Chat options first.";
                    if (destinations.isEmpty()) message.setError(prompt);
                    else picker.performClick();
                    return;
                }
                try {
                    to = Long.parseLong(destinations.get(selected - 1));
                    if (to <= 0 || to > 0xffffffffffffL) throw new NumberFormatException();
                } catch (NumberFormatException invalid) {
                    message.setError("This recipient has an invalid radio ID.");
                    return;
                }
            }
            final long destination = to;
            sendDraft(route, destination, message, dialog::dismiss);
        });
    }

    private void showAttachmentMenu(long recipient) {
        android.app.Dialog sheet = new android.app.Dialog(this);
        LinearLayout panel = attachmentSheetPanel(sheet, "Attach");
        addAttachmentOption(panel, android.R.drawable.ic_menu_gallery, "Photo", "Grayscale thumbnail", () -> {
            sheet.dismiss();
            pickPhoto(recipient);
        });
        addAttachmentOption(panel, android.R.drawable.ic_btn_speak_now, "Voice burst", "Hold to record · up to 5 sec", () -> {
            sheet.dismiss();
            showVoiceRecorder(recipient);
        });
        showAttachmentSheet(sheet, panel);
    }

    private LinearLayout attachmentSheetPanel(android.app.Dialog sheet, String heading) {
        sheet.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = column();
        panel.setPadding(dp(20), dp(20), dp(20), dp(20));
        panel.setBackground(rounded(PANEL, 24));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title = label(heading, 21, WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(secondaryAction("Close", sheet::dismiss), new LinearLayout.LayoutParams(-2, -2));
        panel.addView(header);
        return panel;
    }

    private void showAttachmentSheet(android.app.Dialog sheet, LinearLayout panel) {
        sheet.setContentView(panel);
        sheet.setCanceledOnTouchOutside(true);
        android.view.Window window = sheet.getWindow();
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        window.setGravity(android.view.Gravity.BOTTOM);
        sheet.show();
        window.setLayout(-1, -2);
    }

    private boolean attachmentCanStart() {
        if (registered && photoHistoryId == null && pendingSend == 0) return true;
        Toast.makeText(this, registered ? "GoTen is busy. Wait for the current transmission."
                : "Connect a radio first.", Toast.LENGTH_SHORT).show();
        return false;
    }

    private void addAttachmentOption(LinearLayout panel, int icon, String title, String detail, Runnable action) {
        LinearLayout tile = new LinearLayout(this);
        tile.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(12), dp(12), dp(12), dp(12));
        android.graphics.drawable.Drawable background = rounded(NAVY, 16);
        tile.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff), background, null));
        android.widget.ImageView symbol = new android.widget.ImageView(this);
        symbol.setImageResource(icon);
        symbol.setColorFilter(ORANGE);
        symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.addView(symbol, new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout labels = column();
        labels.setPadding(dp(14), 0, 0, 0);
        labels.addView(label(title, 16, WHITE));
        labels.addView(label(detail, 13, MUTED));
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        tile.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        tile.setContentDescription(title + ", " + detail);
        tile.setFocusable(true);
        tile.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(-1, -2);
        row.topMargin = dp(10);
        panel.addView(tile, row);
    }

    private void showVoiceRecorder(long recipient) {
        String saved = voiceDrafts().getString(Long.toString(recipient), "");
        if (!saved.isEmpty()) {
            showSavedVoiceDraft(recipient, saved);
            return;
        }
        if (!attachmentCanStart()) return;
        if (!VoiceCodec.AVAILABLE) {
            Toast.makeText(this, "Voice is unavailable on this device.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 11);
            return;
        }
        stopVoicePlayback();
        android.app.Dialog dialog = new android.app.Dialog(this);
        LinearLayout panel = attachmentSheetPanel(dialog, "Voice burst");
        TextView hint = label("Release to send · up to 5 sec", 14, MUTED);
        hint.setPadding(0, dp(4), 0, dp(12));
        panel.addView(hint);
        panel.addView(voiceRecordButton(recipient, dialog), new LinearLayout.LayoutParams(-1, dp(76)));
        dialog.setOnDismissListener(ignored -> cancelVoiceRecording());
        showAttachmentSheet(dialog, panel);
    }

    private SharedPreferences voiceDrafts() {
        return getSharedPreferences("voice_drafts", MODE_PRIVATE);
    }

    private void showSavedVoiceDraft(long recipient, String saved) {
        int separator = saved.indexOf(':');
        if (separator != 16) return;
        String id = saved.substring(0, separator);
        String encoded = saved.substring(separator + 1);
        byte[] audio = decodeVoiceData(encoded);
        if (audio == null) return;
        android.app.Dialog dialog = new android.app.Dialog(this);
        LinearLayout panel = attachmentSheetPanel(dialog, "Voice draft");
        panel.addView(secondaryAction("Play recording", () -> playVoice(audio)));
        panel.addView(action("Send voice clip", () -> {
            if (sendAttachment(recipient, encoded, id, true)) {
                voiceDrafts().edit().remove(Long.toString(recipient)).apply();
                dialog.dismiss();
            }
        }));
        panel.addView(secondaryAction("Discard draft", () -> {
            voiceDrafts().edit().remove(Long.toString(recipient)).apply();
            dialog.dismiss();
        }));
        dialog.setOnDismissListener(ignored -> stopVoicePlayback());
        showAttachmentSheet(dialog, panel);
    }

    private void styleVoiceRecordButton(Button control, boolean recording) {
        int color = recording ? WHITE : ORANGE;
        control.setText(recording ? "Recording… release to send" : "Hold to talk");
        control.setTextColor(NAVY);
        control.setTypeface(Typeface.DEFAULT_BOLD);
        control.setTextSize(18);
        control.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x22000000), rounded(color, 20), null));
        android.graphics.drawable.Drawable microphone = getDrawable(android.R.drawable.ic_btn_speak_now);
        if (microphone != null) {
            microphone = microphone.mutate();
            microphone.setTint(NAVY);
            microphone.setBounds(0, 0, dp(24), dp(24));
        }
        control.setCompoundDrawablePadding(dp(8));
        control.setCompoundDrawablesRelativeWithIntrinsicBounds(null, microphone, null, null);
    }

    private Button voiceRecordButton(long recipient, android.app.Dialog dialog) {
        Button control = button("Hold to talk");
        styleVoiceRecordButton(control, false);
        control.setOnClickListener(view -> startVoiceRecording(control, recipient, dialog));
        control.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    startVoiceRecording(control, recipient, dialog);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    if (voiceRecording != null) voiceRecording.released = true;
                    return true;
                case android.view.MotionEvent.ACTION_CANCEL:
                    cancelVoiceRecording();
                    styleVoiceRecordButton(control, false);
                    return true;
                default: return true;
            }
        });
        return control;
    }

    private void startVoiceRecording(Button button, long recipient, android.app.Dialog dialog) {
        if (voiceRecording != null || !dialog.isShowing() || !attachmentCanStart()) return;
        VoiceCodec.Recording recording = new VoiceCodec.Recording();
        voiceRecording = recording;
        CharSequence label = button.getText();
        button.setText("Recording…");
        new Thread(() -> {
            byte[] audio;
            try {
                audio = recording.record();
            } catch (RuntimeException unavailable) {
                audio = null;
            }
            byte[] result = audio;
            runOnUiThread(() -> {
                if (voiceRecording != recording) return;
                voiceRecording = null;
                activeVoiceControl = null;
                if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                styleVoiceRecordButton(button, false);
                if (VoiceCodec.durationMs(result) == 0) {
                    Toast.makeText(this, "No voice clip recorded. Hold the button while speaking.",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                String encoded = android.util.Base64.encodeToString(result,
                        android.util.Base64.NO_WRAP | android.util.Base64.URL_SAFE);
                String id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                dialog.dismiss();
                if (!sendAttachment(recipient, encoded, id, true)) {
                    String saved = id + ":" + encoded;
                    voiceDrafts().edit().putString(Long.toString(recipient), saved).apply();
                    showSavedVoiceDraft(recipient, saved);
                }
            });
        }, "GoTen-voice-recording").start();
    }

    private void cancelVoiceRecording() {
        if (voiceRecording != null) {
            voiceRecording.canceled = true;
            voiceRecording = null;
        }
        if (activeVoiceControl != null) {
            styleVoiceRecordButton(activeVoiceControl, false);
            activeVoiceControl = null;
        }
    }

    private void playVoice(byte[] encoded) {
        if (!VoiceCodec.AVAILABLE || VoiceCodec.durationMs(encoded) == 0) return;
        stopVoicePlayback();
        short[] pcm = VoiceCodec.decode(encoded);
        if (pcm == null) return;
        android.media.AudioTrack player = null;
        try {
            player = new android.media.AudioTrack.Builder()
                    .setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new android.media.AudioFormat.Builder().setSampleRate(VoiceCodec.RATE)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(pcm.length * 2).build();
            if (player.write(pcm, 0, pcm.length) != pcm.length) {
                player.release();
                return;
            }
            player.play();
            voicePlayback = player;
            android.media.AudioTrack active = player;
            handler.postDelayed(() -> {
                if (voicePlayback == active) stopVoicePlayback();
            }, VoiceCodec.durationMs(encoded) + 400L);
        } catch (RuntimeException unavailable) {
            if (player != null) player.release();
            Toast.makeText(this, "Could not play voice clip.", Toast.LENGTH_SHORT).show();
        }
    }

    private void stopVoicePlayback() {
        if (voicePlayback != null) {
            voicePlayback.release();
            voicePlayback = null;
        }
    }

    private void retryVoice(long recipient, String encoded, String id) {
        if (voicePacketCount(encoded) <= VOICE_PACKETS) {
            sendAttachment(recipient, encoded, id, true);
            return;
        }
        if (!VoiceCodec.AVAILABLE) return;
        byte[] previous = decodeVoiceData(encoded);
        short[] pcm = previous == null ? null : VoiceCodec.decode(previous);
        byte[] compressed = pcm == null ? null : VoiceCodec.encode(pcm, VoiceCodec.CURRENT_MODE);
        if (compressed == null) {
            Toast.makeText(this, "Could not compress the older voice clip.", Toast.LENGTH_SHORT).show();
            return;
        }
        sendAttachment(recipient, android.util.Base64.encodeToString(compressed,
                        android.util.Base64.NO_WRAP | android.util.Base64.URL_SAFE),
                UUID.randomUUID().toString().replace("-", "").substring(0, 16), true);
    }

    private int voicePartSize(byte[] audio) {
        return audio != null && audio[0] == VoiceCodec.CURRENT_MODE ? VOICE_PART : PHOTO_PART;
    }

    private int voicePacketCount(String encoded) {
        int partSize = voicePartSize(decodeVoiceData(encoded));
        return (encoded.length() + partSize - 1) / partSize;
    }

    private byte[] decodeVoiceData(String encoded) {
        if (encoded.length() > LEGACY_VOICE_PACKETS * PHOTO_PART) return null;
        try {
            byte[] bytes = android.util.Base64.decode(encoded, android.util.Base64.URL_SAFE);
            return VoiceCodec.durationMs(bytes) > 0 ? bytes : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private void pickPhoto(long recipient) {
        if (!attachmentCanStart()) return;
        photoRecipient = recipient;
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PHOTO_REQUEST);
        } catch (android.content.ActivityNotFoundException unavailable) {
            Toast.makeText(this, "No photo picker is available.", Toast.LENGTH_LONG).show();
        }
    }

    private void previewPhoto(Uri uri, long recipient) {
        new android.app.AlertDialog.Builder(this).setTitle("Photo detail")
                .setItems(new String[]{"Fast · up to " + FAST_PHOTO_PACKETS + " packets",
                        "More detail · up to " + DETAIL_PHOTO_PACKETS + " packets"},
                        (dialog, choice) -> preparePhoto(uri, recipient, choice == 1))
                .setNegativeButton("Cancel", null).show();
    }

    private void preparePhoto(Uri uri, long recipient, boolean detailed) {
        int maxEdge = detailed ? DETAIL_PHOTO_EDGE : 64;
        int packetLimit = detailed ? DETAIL_PHOTO_PACKETS : FAST_PHOTO_PACKETS;
        int maxBytes = packetLimit * PHOTO_PART / 4 * 3;
        new Thread(() -> {
            try {
                android.graphics.Bitmap bitmap = readPhotoBitmap(uri, maxEdge);
                if (bitmap == null) throw new java.io.IOException("Cannot read image");
                float scale = Math.min(1f, Math.min((float) maxEdge / bitmap.getWidth(),
                        (float) maxEdge / bitmap.getHeight()));
                int width = Math.max(1, Math.round(bitmap.getWidth() * scale));
                int height = Math.max(1, Math.round(bitmap.getHeight() * scale));
                android.graphics.Bitmap gray = android.graphics.Bitmap.createBitmap(width, height,
                        android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas canvas = new android.graphics.Canvas(gray);
                canvas.drawColor(android.graphics.Color.WHITE);
                android.graphics.ColorMatrix matrix = new android.graphics.ColorMatrix();
                matrix.setSaturation(0);
                android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
                paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(matrix));
                canvas.drawBitmap(bitmap, null, new android.graphics.Rect(0, 0, width, height), paint);
                String encoded = encodeRadioPhoto(gray, maxBytes);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    android.widget.ImageView image = photoView(encoded);
                    new android.app.AlertDialog.Builder(this).setTitle(detailed ? "Send detailed photo?" : "Send thumbnail?")
                            .setMessage(photoPacketCount(encoded) + " of " + packetLimit + " radio packets")
                            .setView(image).setNegativeButton("Cancel", null)
                            .setPositiveButton("Send", (dialog, which) -> sendPhoto(recipient, encoded)).show();
                });
            } catch (java.io.IOException | RuntimeException invalid) {
                runOnUiThread(() -> Toast.makeText(this, "Could not prepare that photo.", Toast.LENGTH_LONG).show());
            }
        }, "GoTen-thumbnail").start();
    }

    @SuppressWarnings("deprecation")
    private String encodeRadioPhoto(android.graphics.Bitmap image, int maxBytes) throws java.io.IOException {
        android.graphics.Bitmap.CompressFormat format = Build.VERSION.SDK_INT >= 30
                ? android.graphics.Bitmap.CompressFormat.WEBP_LOSSY : android.graphics.Bitmap.CompressFormat.WEBP;
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(maxBytes);
        android.graphics.Bitmap candidate = image;
        while (true) {
            for (int quality = 90; quality >= 20; quality -= 5) {
                bytes.reset();
                if (candidate.compress(format, quality, bytes) && bytes.size() <= maxBytes) {
                    return android.util.Base64.encodeToString(bytes.toByteArray(),
                            android.util.Base64.NO_WRAP | android.util.Base64.URL_SAFE);
                }
            }
            int width = candidate.getWidth();
            int height = candidate.getHeight();
            if (width == 1 && height == 1) throw new java.io.IOException("Could not compress thumbnail");
            candidate = android.graphics.Bitmap.createScaledBitmap(candidate,
                    Math.max(1, width * 7 / 8), Math.max(1, height * 7 / 8), true);
        }
    }

    private static int photoPacketCount(String encoded) {
        return (encoded.length() + PHOTO_PART - 1) / PHOTO_PART;
    }

    private void retryPhoto(long recipient, String encoded, String id) {
        if (photoPacketCount(encoded) <= DETAIL_PHOTO_PACKETS) {
            sendPhoto(recipient, encoded, id);
            return;
        }
        android.graphics.Bitmap previous = decodePhoto(encoded);
        if (previous == null) return;
        try {
            sendPhoto(recipient, encodeRadioPhoto(previous, DETAIL_PHOTO_PACKETS * PHOTO_PART / 4 * 3));
        } catch (java.io.IOException invalid) {
            Toast.makeText(this, "Could not recompress the older photo.", Toast.LENGTH_LONG).show();
        }
    }

    private android.graphics.Bitmap readPhotoBitmap(Uri uri, int maxEdge) throws java.io.IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            return android.graphics.ImageDecoder.decodeBitmap(
                    android.graphics.ImageDecoder.createSource(getContentResolver(), uri),
                    (decoder, info, source) -> {
                        decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                        android.util.Size size = info.getSize();
                        float scale = Math.min(1f, (float) maxEdge / Math.max(size.getWidth(), size.getHeight()));
                        decoder.setTargetSize(Math.max(1, Math.round(size.getWidth() * scale)),
                                Math.max(1, Math.round(size.getHeight() * scale)));
                    });
        }
        android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (java.io.InputStream stream = getContentResolver().openInputStream(uri)) {
            android.graphics.BitmapFactory.decodeStream(stream, null, options);
        }
        int dimension = Math.max(options.outWidth, options.outHeight);
        if (dimension <= 0) throw new java.io.IOException("Unsupported image");
        options.inSampleSize = 1;
        while (dimension / options.inSampleSize > 2 * maxEdge) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        try (java.io.InputStream stream = getContentResolver().openInputStream(uri)) {
            return android.graphics.BitmapFactory.decodeStream(stream, null, options);
        }
    }

    private void sendPhoto(long recipient, String encoded) {
        sendPhoto(recipient, encoded, UUID.randomUUID().toString().replace("-", "").substring(0, 16));
    }

    private void sendPhoto(long recipient, String encoded, String id) {
        sendAttachment(recipient, encoded, id, false);
    }

    private boolean sendAttachment(long recipient, String encoded, String id, boolean voice) {
        if (!attachmentCanStart()) return false;
        String key = privateKey(recipient);
        if (key.isEmpty()) {
            beginKeySetup(recipient);
            Toast.makeText(this, "Setting up encryption. Try again once it is ready.", Toast.LENGTH_LONG).show();
            return false;
        }
        byte[] voiceData = voice ? decodeVoiceData(encoded) : null;
        if (voice && voiceData == null) {
            Toast.makeText(this, "Invalid voice clip.", Toast.LENGTH_SHORT).show();
            return false;
        }
        int partSize = voice ? voicePartSize(voiceData) : PHOTO_PART;
        int count = (encoded.length() + partSize - 1) / partSize;
        if (count < 1 || count > (voice ? VOICE_PACKETS : DETAIL_PHOTO_PACKETS)) {
            Toast.makeText(this, voice ? "Voice exceeds the 20-packet limit."
                    : "Photo exceeds the 30-packet limit.", Toast.LENGTH_LONG).show();
            return false;
        }
        sendingVoice = voice;
        photoRecipient = recipient;
        photoHistoryId = id;
        photoKey = key;
        photoPartCount = count;
        for (int index = 0; index < count; index++) {
            photoParts.add((voice ? VOICE_PACKET : PHOTO_PACKET) + photoHistoryId + ":" + index + ":" + count + ":"
                    + encoded.substring(index * partSize, Math.min(encoded.length(), (index + 1) * partSize)));
        }
        outgoingHistory().edit().putString(photoHistoryId, new org.json.JSONArray()
                .put(recipient).put((voice ? VOICE_MESSAGE : PHOTO_MESSAGE) + encoded)
                .put("Sending " + attachmentName() + " · 0/" + count)
                .put(System.currentTimeMillis()).put(V1Protocol.DIRECT).toString()).apply();
        renderInbox();
        sendNextPhotoPart();
        return true;
    }

    private void sendNextPhotoPart() {
        if (photoHistoryId == null) return;
        if (!registered) {
            finishPhoto("Transfer stopped: radio disconnected");
            return;
        }
        if (pendingSend != 0 || inboxSequence != 0) {
            handler.postDelayed(sendPhotoPart, 500);
            return;
        }
        String part = photoParts.pollFirst();
        if (part == null) {
            finishPhoto("Awaiting " + attachmentName() + " confirmation");
            return;
        }
        try {
            part = protectDirect(photoRecipient, part, photoKey);
            byte[] payload = V1Protocol.textMessage(V1Protocol.DIRECT, photoRecipient,
                    Long.parseLong(profile.getString("gid", "")), "", part,
                    (int) (System.currentTimeMillis() / 1000), ++messageCounter, 0x3fff);
            photoPartSending = true;
            pendingMessagePayload = payload;
            busySendRetries = 0;
            pendingSend = nextSequence();
            armSendTimeout(30000);
            queueFrame(connection, V1Protocol.frame(V1Protocol.SEND_MESSAGE, pendingSend, payload));
        } catch (IllegalArgumentException invalid) {
            finishPhoto("Could not send " + attachmentName());
        }
    }

    private void finishPhoto(String result) {
        handler.removeCallbacks(sendPhotoPart);
        photoPartSending = false;
        photoParts.clear();
        photoKey = "";
        String id = photoHistoryId;
        photoHistoryId = null;
        if (id == null) return;
        org.json.JSONArray row = outgoingRow(id);
        if (row != null) setOutgoingStatus(id, row, result);
    }

    private String attachmentName() {
        return sendingVoice ? "voice" : "photo";
    }

    private String receivePhotoPart(long sender, String text, String key) {
        String[] fields = text.split(":", 5);
        boolean voice = text.startsWith(VOICE_PACKET);
        if (fields.length != 5 || !fields[1].matches("[a-f0-9]{16}")
                || !fields[2].matches("[0-9]{1,2}") || !fields[3].matches("[0-9]{1,2}")
                || fields[4].length() > (voice ? VOICE_PART : PHOTO_PART)
                || !fields[4].matches("[A-Za-z0-9_=-]+")) return null;
        int index = Integer.parseInt(fields[2]);
        int count = Integer.parseInt(fields[3]);
        if (count < 1 || count > (voice ? LEGACY_VOICE_PACKETS : LEGACY_PHOTO_PACKETS) || index >= count) return null;
        String id = fields[0] + ":" + sender + ":" + fields[1] + ":" + key;
        if (!incomingPhotos.containsKey(id) && incomingPhotos.size() >= 12) {
            incomingPhotos.remove(incomingPhotos.keySet().iterator().next());
        }
        String[] parts = incomingPhotos.get(id);
        if (parts == null) {
            parts = new String[count];
            incomingPhotos.put(id, parts);
        }
        if (parts.length != count) return null;
        parts[index] = fields[4];
        for (String part : parts) if (part == null) return null;
        incomingPhotos.remove(id);
        String encoded = android.text.TextUtils.join("", parts);
        if (voice ? decodeVoiceData(encoded) == null : decodePhoto(encoded) == null) return null;
        return (voice ? VOICE_MESSAGE : PHOTO_MESSAGE) + encoded;
    }

    private android.graphics.Bitmap decodePhoto(String encoded) {
        try {
            if (encoded.length() > LEGACY_PHOTO_PACKETS * PHOTO_PART) return null;
            byte[] bytes = android.util.Base64.decode(encoded, android.util.Base64.URL_SAFE);
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > DETAIL_PHOTO_EDGE || bounds.outHeight > DETAIL_PHOTO_EDGE
                    || (!"image/jpeg".equals(bounds.outMimeType) && !"image/webp".equals(bounds.outMimeType))) {
                return null;
            }
            return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private android.widget.ImageView photoView(String encoded) {
        android.widget.ImageView view = new android.widget.ImageView(this);
        view.setImageBitmap(decodePhoto(encoded));
        view.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        view.setMinimumHeight(dp(120));
        view.setContentDescription("Radio thumbnail");
        return view;
    }

    private String attachmentPreview(String body) {
        if (body.startsWith(VOICE_MESSAGE)) return "Voice clip";
        if (body.startsWith(PHOTO_MESSAGE)) return "Photo";
        return body;
    }

    private void addChatBody(LinearLayout rows, String message, Runnable longPress) {
        if (message.startsWith(VOICE_MESSAGE)) {
            byte[] audio = decodeVoiceData(message.substring(VOICE_MESSAGE.length()));
            int duration = VoiceCodec.durationMs(audio);
            if (duration > 0) rows.addView(secondaryAction(
                    String.format(Locale.ROOT, "Play voice · %.1f sec", duration / 1000f), () -> playVoice(audio)));
            return;
        }
        View body = message.startsWith(PHOTO_MESSAGE)
                ? photoView(message.substring(PHOTO_MESSAGE.length())) : label(message, 16, WHITE);
        if (longPress != null) body.setOnLongClickListener(view -> { longPress.run(); return true; });
        rows.addView(body);
    }

    private void sendDraft(int route, long destination, EditText input, Runnable afterSend) {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) {
            input.setError("Enter a message");
            return;
        }
        if (!registered || pendingSend != 0 || inboxSequence != 0) {
            input.setError("Connect a radio or wait for the current send");
            return;
        }
        try {
            transmit(route, destination, text);
            afterSend.run();
        } catch (IllegalArgumentException invalid) {
            input.setError(invalid.getMessage());
        }
    }

    private void submitSend(Runnable send) {
        if (!registered || pendingSend != 0 || inboxSequence != 0) {
            Toast.makeText(this, "Connect a radio or wait for the current command.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        send.run();
    }

    private void transmit(int route, long to, String body) {
        transmit(route, to, body, UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                System.currentTimeMillis());
    }

    private void transmit(int route, long to, String body, String id, long createdAt) {
        if (body.isEmpty()) throw new IllegalArgumentException("Enter a message");
        String wire = route == V1Protocol.DIRECT ? REQUEST_RECEIPT + id + ":" + body : body;
        org.json.JSONObject members = new org.json.JSONObject();
        if (route == V1Protocol.GROUP) {
            List<String> encoded = new ArrayList<>();
            for (String gid : new TreeSet<>(groupRosters().getStringSet(Long.toString(to), Collections.emptySet()))) {
                try {
                    encoded.add(Long.toString(Long.parseLong(gid), 36));
                    members.put(gid, false);
                } catch (NumberFormatException | org.json.JSONException invalid) {
                    throw new IllegalArgumentException("Invalid group receipt member", invalid);
                }
            }
            if (!encoded.isEmpty()) {
                String audience = encoded.size() > 6 ? "*" : android.text.TextUtils.join(",", encoded);
                wire = "GTG:" + id + ":" + audience + ":" + body;
            }
        }
        if (route == V1Protocol.DIRECT || route == V1Protocol.GROUP) {
            String key = route == V1Protocol.GROUP ? groupKey(to) : privateKey(to);
            if (key.isEmpty()) {
                if (route == V1Protocol.DIRECT) {
                    holdPrivateText(to, body, id, createdAt);
                    return;
                }
                throw new IllegalArgumentException("Group encryption is not ready. Ask the organizer to invite you.");
            }
            wire = protectDirect(to, wire, key);
        }
        byte[] payload = V1Protocol.textMessage(route, to, Long.parseLong(profile.getString("gid", "")),
                body.startsWith(SECURE_INVITE) ? "" : profile.getString("name", ""), wire,
                (int) (System.currentTimeMillis() / 1000), ++messageCounter, 0x3fff);
        pendingSend = nextSequence();
        pendingMessageId = id;
        pendingMessagePayload = payload;
        busySendRetries = 0;
        String savedBody = body.startsWith(SECURE_INVITE)
                ? "Encrypted group invitation" : body;
        outgoingHistory().edit().putString(id, new org.json.JSONArray()
                .put(to).put(savedBody).put("Sending").put(createdAt).put(route).put(members).toString()).apply();
        renderInbox();
        state.setText("Sending to radio…");
        handler.postDelayed(sendTimeout, route == V1Protocol.DIRECT ? 30000 : 12000);
        queueFrame(connection, V1Protocol.frame(V1Protocol.SEND_MESSAGE, pendingSend, payload));
    }

    private boolean canRetryText(String id, org.json.JSONArray row) {
        if (row == null || row.optInt(4) != V1Protocol.DIRECT || id.equals(pendingMessageId)) return false;
        String body = row.optString(1);
        String status = row.optString(2);
        return !body.isEmpty() && !body.startsWith(PHOTO_MESSAGE) && !body.startsWith(VOICE_MESSAGE)
                && !body.startsWith(PIN_PREFIX) && !body.startsWith(GROUP_INVITE)
                && !waitingTexts.containsValue(id) && !body.equals("Encrypted group invitation")
                && !status.equals("Recipient confirmed") && !status.equals("Location sharing stopped");
    }

    private void retryText(String id) {
        org.json.JSONArray row = outgoingRow(id);
        if (!canRetryText(id, row)) return;
        submitSend(() -> {
            try {
                transmit(V1Protocol.DIRECT, row.optLong(0), row.optString(1), id, row.optLong(3));
            } catch (IllegalArgumentException invalid) {
                Toast.makeText(this, invalid.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    private int nextSequence() {
        messageSequence = messageSequence == 255 ? 2 : messageSequence + 1;
        return messageSequence;
    }

    private void configureRepeating() {
        if (!registered) {
            Toast.makeText(this, "Connect a radio first.", Toast.LENGTH_SHORT).show();
            return;
        }
        EditText input = new EditText(this);
        input.setHint("Recipient GID or emergency text");
        LinearLayout options = column();
        options.addView(input);
        Map<String, ?> contacts = addressBook().getAll();
        List<String> gids = new ArrayList<>(contacts.keySet());
        gids.sort((left, right) -> contacts.get(left).toString().compareToIgnoreCase(contacts.get(right).toString()));
        List<String> names = new ArrayList<>();
        names.add("Enter a GID manually");
        for (String gid : gids) names.add(contacts.get(gid) + " (" + gid + ")");
        Spinner contact = new Spinner(this);
        contact.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        options.addView(contact);
        new android.app.AlertDialog.Builder(this).setTitle("Periodic sharing or beacon")
                .setMessage("GPS updates go to one GID. An emergency beacon broadcasts your text to nearby radios.")
                .setView(options).setPositiveButton("GPS updates", (dialog, which) -> {
                    try {
                        int selected = contact.getSelectedItemPosition();
                        long gid = Long.parseLong(selected > 0 ? gids.get(selected - 1) : input.getText().toString().trim());
                        if (gid <= 0 || gid > 0xffffffffffffL) throw new IllegalArgumentException();
                        if (Build.VERSION.SDK_INT < 30 || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                                != PackageManager.PERMISSION_GRANTED) {
                            Toast.makeText(this, "Get a GPS fix first on Android 11 or later.", Toast.LENGTH_LONG).show();
                            return;
                        }
                        startLocationSharing(gid);
                    } catch (IllegalArgumentException invalid) {
                        Toast.makeText(this, "Enter a valid recipient GID.", Toast.LENGTH_LONG).show();
                    }
                }).setNeutralButton("Emergency beacon", (dialog, which) -> {
                    String text = input.getText().toString().trim();
                    if (!text.isEmpty()) startRepeating(text);
                }).setNegativeButton("Cancel", null).show();
    }

    private void startLocationSharing(long fallbackGid) {
        String[] intervals = {"1 minute", "2 minutes", "3 minutes", "4 minutes", "5 minutes",
                "6 minutes", "7 minutes", "8 minutes", "9 minutes", "10 minutes"};
        String gid = Long.toString(fallbackGid);
        String recipient = addressBook().getString(gid, gid);
        new android.app.AlertDialog.Builder(this).setTitle("Share location with " + recipient)
                .setItems(intervals, (dialog, which) -> {
                    if (!registered) return;
                    if (privateKey(fallbackGid).isEmpty()) {
                        beginKeySetup(fallbackGid);
                        Toast.makeText(this, "Setting up encryption. Start sharing after it is ready.",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    repeatRecipient = fallbackGid;
                    locationInterval = 60000L * (which + 1);
                    startRepeating(null);
                }).setNegativeButton("Cancel", null).show();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (LocationSharingService.STOP_SHARING.equals(intent.getAction()) && beaconText == null) stopRepeating();
        openNotificationChat(intent);
    }

    private boolean openNotificationChat(Intent intent) {
        if (intent == null || !OPEN_CHAT.equals(intent.getAction())) return false;
        intent.setAction(null);
        int mode = intent.getIntExtra("mode", -1);
        long destination = intent.getLongExtra("destination", 0);
        if (mode < V1Protocol.DIRECT || mode > V1Protocol.EMERGENCY) return false;
        if (mode <= V1Protocol.GROUP && (destination <= 0 || destination > 0xffffffffffffL)) return false;
        if (mode >= V1Protocol.SHOUT && destination != 0) return false;
        String name;
        if (mode == V1Protocol.DIRECT) {
            String gid = Long.toString(destination);
            if (blockedSenders().contains(gid)) return false;
            String suggested = intent.getStringExtra("senderName");
            name = addressBook().getString(gid, suggested == null || suggested.isEmpty() ? gid : suggested);
        } else if (mode == V1Protocol.GROUP) {
            name = "Group " + destination;
        } else {
            name = mode == V1Protocol.SHOUT ? "Shout" : "Emergency";
        }
        handler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (openThread != null && openThread.isShowing()
                    && openThreadMode == mode && openThreadDestination == destination) return;
            openConversation(name, mode, destination);
        });
        return true;
    }

    private long sharingStartingUntil;
    private final Runnable checkSharing = this::checkLocationSharing;

    private void checkLocationSharing() {
        if (!repeating || beaconText != null) return;
        LocationManager manager = getSystemService(LocationManager.class);
        boolean permission = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean serviceReady = LocationSharingService.active
                || android.os.SystemClock.elapsedRealtime() < sharingStartingUntil;
        if (!permission || !serviceReady || manager == null
                || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            stopRepeating();
            Toast.makeText(this, "Location sharing stopped. Check GPS and location access.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        handler.postDelayed(checkSharing, 2000);
    }

    private int sharingGeneration;
    private LinearLayout sharingBanner;
    private LinearLayout threadSharingBanner;

    private LinearLayout newSharingBanner() {
        LinearLayout banner = new LinearLayout(this);
        banner.setGravity(android.view.Gravity.CENTER_VERTICAL);
        banner.setPadding(dp(10), dp(4), dp(4), dp(4));
        banner.setBackground(rounded(0xff4a3020, 12));
        TextView notice = label("", 14, ORANGE);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        banner.addView(notice, new LinearLayout.LayoutParams(0, -2, 1));
        banner.addView(secondaryAction("Stop sharing", this::stopRepeating),
                new LinearLayout.LayoutParams(-2, -2));
        return banner;
    }

    private void refreshSharingBanners() {
        boolean active = repeating && beaconText == null;
        String gid = Long.toString(repeatRecipient);
        for (LinearLayout banner : new LinearLayout[]{sharingBanner, threadSharingBanner}) {
            if (banner == null) continue;
            banner.setVisibility(active ? View.VISIBLE : View.GONE);
            if (active) ((TextView) banner.getChildAt(0)).setText("Sharing your location with "
                    + addressBook().getString(gid, gid));
        }
    }

    private void startRepeating(String emergencyText) {
        if (emergencyText == null) {
            Intent service = new Intent(this, LocationSharingService.class);
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
                else startService(service);
            } catch (IllegalStateException | SecurityException denied) {
                Toast.makeText(this, "Open GoTen and allow location access before starting auto-share.", Toast.LENGTH_LONG).show();
                return;
            }
        }
        sharingGeneration++;
        beaconText = emergencyText;
        repeating = true;
        String gid = Long.toString(repeatRecipient);
        repeatButton.setText(emergencyText == null
                ? "Stop sharing with " + addressBook().getString(gid, gid) : "Stop emergency beacon");
        refreshSharingBanners();
        if (emergencyText == null) {
            sharingStartingUntil = android.os.SystemClock.elapsedRealtime() + 5000;
            handler.removeCallbacks(checkSharing);
            handler.post(checkSharing);
        }
        handler.post(repeatSend);
    }

    private void stopRepeating() {
        if (repeating && beaconText == null) stopService(new Intent(this, LocationSharingService.class));
        sharingGeneration++;
        repeating = false;
        handler.removeCallbacks(repeatSend);
        handler.removeCallbacks(checkSharing);
        if (pendingPeriodicLocation && waitingBusyRetry) {
            handler.removeCallbacks(retryBusySend);
            waitingBusyRetry = false;
            pendingPeriodicLocation = false;
            pendingSend = 0;
            pendingMessagePayload = null;
            updateOutgoing("Location sharing stopped");
            handler.post(this::scheduleInbox);
        }
        if (repeatButton != null) repeatButton.setText("Periodic sharing or beacon");
        refreshSharingBanners();
    }

    private void sendRepeatedUpdate() {
        if (!repeating || !registered) return;
        if (pendingSend != 0 || inboxSequence != 0) {
            handler.postDelayed(repeatSend, 2000);
            return;
        }
        if (beaconText != null) {
            try {
                transmit(V1Protocol.EMERGENCY, 0, beaconText);
            } catch (IllegalArgumentException invalid) {
                stopRepeating();
                state.setText(invalid.getMessage());
                return;
            }
        } else if (!LocationSharingService.active) {
            handler.postDelayed(repeatSend, 2000);
            return;
        } else if (Build.VERSION.SDK_INT >= 30
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            long recipient = repeatRecipient;
            int generation = sharingGeneration;
            getSystemService(LocationManager.class).getCurrentLocation(
                    LocationManager.GPS_PROVIDER, null, getMainExecutor(), fix -> {
                        if (fix != null && generation == sharingGeneration && repeating && registered
                                && beaconText == null && LocationSharingService.active
                                && recipient == repeatRecipient && pendingSend == 0 && inboxSequence == 0
                                && !privateKey(recipient).isEmpty()) {
                            try {
                                transmit(V1Protocol.DIRECT, recipient, PIN_PREFIX
                                        + new Coordinates(fix.getLatitude(), fix.getLongitude()).text());
                                pendingPeriodicLocation = pendingSend != 0;
                            } catch (IllegalArgumentException invalid) {
                                stopRepeating();
                                state.setText(invalid.getMessage());
                                Toast.makeText(this, "Location sharing stopped. " + invalid.getMessage(),
                                        Toast.LENGTH_LONG).show();
                            }
                        }
                    });
        }
        handler.postDelayed(repeatSend, beaconText == null ? locationInterval : 120000);
    }

    private void scheduleInbox() {
        handler.removeCallbacks(pollInbox);
        if (!keyReplies.isEmpty()) {
            long peer = keyReplies.iterator().next();
            if (sendKeyPacket(peer, KEY_RESPONSE)) {
                keyReplies.remove(peer);
                return;
            }
        }
        if (registered && pendingSend == 0 && inboxSequence == 0 && photoHistoryId == null) {
            Iterator<Map.Entry<Long, String>> waiting = waitingTexts.entrySet().iterator();
            while (waiting.hasNext()) {
                Map.Entry<Long, String> entry = waiting.next();
                long peer = entry.getKey();
                if (privateKey(peer).isEmpty()) {
                    beginKeySetup(peer);
                    if (pendingSend != 0) return;
                    continue;
                }
                String id = entry.getValue();
                waiting.remove();
                org.json.JSONArray row = outgoingRow(id);
                if (row != null) {
                    try {
                        transmit(V1Protocol.DIRECT, peer, row.optString(1), id, row.optLong(3));
                        return;
                    } catch (IllegalArgumentException invalid) {
                        setOutgoingStatus(id, row, "Encryption send failed");
                    }
                }
            }
        }
        if (!groupInvites.isEmpty() && SystemClock.elapsedRealtime() >= inviteDeadline) {
            groupInvites.clear();
            Toast.makeText(this, "Some group invitations are still pending. Use Invite again.",
                    Toast.LENGTH_LONG).show();
        }
        if (registered && pendingSend == 0 && inboxSequence == 0 && photoHistoryId == null
                && !groupInvites.isEmpty()) {
            Iterator<GroupInvitation> invites = groupInvites.iterator();
            while (invites.hasNext()) {
                GroupInvitation invite = invites.next();
                if (privateKey(invite.peer).isEmpty()) continue;
                invites.remove();
                try {
                    transmit(V1Protocol.DIRECT, invite.peer, SECURE_INVITE + inviteGroup + ":"
                            + groupKey(Long.parseLong(inviteGroup)), invite.id, invite.createdAt);
                    invite.attempts++;
                    activeGroupInvite = invite;
                    return;
                } catch (IllegalArgumentException invalid) {
                    Toast.makeText(this, "Could not send an encrypted group invitation.", Toast.LENGTH_SHORT).show();
                }
            }
            for (GroupInvitation invite : groupInvites) {
                beginKeySetup(invite.peer);
                if (pendingSend != 0) return;
            }
        }
        if (registered && pendingSend == 0 && inboxSequence == 0 && photoHistoryId == null) {
            Iterator<PendingReceipt> receipts = receiptsToSend.iterator();
            while (receipts.hasNext()) {
                PendingReceipt receipt = receipts.next();
                if (SystemClock.elapsedRealtime() >= receipt.expiresAt) {
                    receipts.remove();
                    continue;
                }
                String key = receipt.key == null ? privateKey(receipt.peer) : receipt.key;
                if (receipt.key == null && key.isEmpty()) continue;
                receipts.remove();
                try {
                    String wire = key.isEmpty() ? RECEIPT + receipt.id
                            : PrivateMessages.encrypt(key, Long.parseLong(profile.getString("gid", "")),
                                    receipt.peer, RECEIPT + receipt.id);
                    byte[] payload = V1Protocol.textMessage(V1Protocol.DIRECT, receipt.peer,
                            Long.parseLong(profile.getString("gid", "")), "", wire,
                            (int) (System.currentTimeMillis() / 1000), ++messageCounter, 0x3fff);
                    pendingSend = nextSequence();
                    handler.postDelayed(sendTimeout, 12000);
                    queueFrame(connection, V1Protocol.frame(V1Protocol.SEND_MESSAGE, pendingSend, payload));
                    return;
                } catch (java.security.GeneralSecurityException | IllegalArgumentException invalid) {
                    android.util.Log.w("GoTen", "Could not prepare a delivery receipt", invalid);
                }
            }
            for (PendingReceipt receipt : receiptsToSend) {
                if (receipt.key != null) continue;
                beginKeySetup(receipt.peer);
                if (pendingSend != 0) return;
            }
        }
        if (registered) handler.postDelayed(pollInbox, inboxSignaled ? 0 : statusSubscribed ? 10000 : 3000);
    }

    private void inboxCommand(int opcode) {
        if (opcode == V1Protocol.READ_MESSAGE) inboxSignaled = false;
        inboxOpcode = opcode;
        inboxSequence = nextSequence();
        handler.postDelayed(inboxTimeout, 6000);
        queueFrame(connection, V1Protocol.frame(opcode, inboxSequence, new byte[0]));
    }

    private void handleInbox(byte[] packet) {
        handler.removeCallbacks(inboxTimeout);
        inboxSequence = 0;
        boolean ok = (packet[0] & 255) == (inboxOpcode | 0x40);
        if (ok && inboxOpcode == V1Protocol.SYSTEM_INFO) {
            radioCharge = V1Protocol.batteryPercent(packet);
            updateConnectionStatus();
        }
        if (ok && inboxOpcode == V1Protocol.READ_MESSAGE && packet.length > 2) {
            V1Protocol.Incoming incoming = V1Protocol.decodeMessage(packet);
            if (incoming != null) showIncoming(incoming);
            inboxCommand(V1Protocol.NEXT_MESSAGE);
        } else if (ok && inboxOpcode == V1Protocol.NEXT_MESSAGE) {
            inboxCommand(V1Protocol.READ_MESSAGE);
        } else {
            scheduleInbox();
        }
    }

    private void showIncoming(V1Protocol.Incoming incoming) {
        if (blockedSenders().contains(Long.toString(incoming.sender))) return;
        String text = incoming.text;
        boolean group = incoming.mode == V1Protocol.GROUP;
        boolean direct = incoming.mode == V1Protocol.DIRECT || incoming.mode == -1;
        if (direct && (text.startsWith(KEY_REQUEST) || text.startsWith(KEY_RESPONSE))) {
            receiveKeyPacket(incoming.sender, text, text.startsWith(KEY_REQUEST));
            return;
        }
        String peerKey = privateKey(incoming.sender);
        String key = group ? groupKey(incoming.destination) : peerKey;
        boolean encrypted = text.startsWith(PrivateMessages.PREFIX);
        if (encrypted && !group && !direct) return;
        if (encrypted) {
            if (key.isEmpty()) return;
            try {
                text = PrivateMessages.decrypt(key, incoming.sender,
                        group ? incoming.destination : Long.parseLong(profile.getString("gid", "")), text);
                incoming = new V1Protocol.Incoming(incoming.sender, incoming.name, text, incoming.mode, incoming.destination);
            } catch (java.security.GeneralSecurityException | IllegalArgumentException invalid) {
                return;
            }
        }
        if (text.startsWith(PHOTO_MESSAGE) || text.startsWith(VOICE_MESSAGE)) return;
        if (text.startsWith(PHOTO_PACKET) || text.startsWith(VOICE_PACKET)) {
            if (incoming.mode != V1Protocol.DIRECT && incoming.mode != -1) return;
            String attachment = receivePhotoPart(incoming.sender, text, encrypted ? key : "");
            if (attachment == null) return;
            String id = text.substring(4, 20);
            saveReceiptedIncoming(incoming, attachment, id, encrypted ? key : "");
            return;
        }
        if (direct && encrypted && text.matches("GTACK:[0-9a-f]{16}")) {
            String id = text.substring(RECEIPT.length());
            org.json.JSONArray row = outgoingRow(id);
            if (row != null && row.optInt(4) == V1Protocol.GROUP) {
                org.json.JSONObject members = row.optJSONObject(5);
                String sender = Long.toString(incoming.sender);
                if (members != null && members.has(sender) && (encrypted || key.isEmpty())) {
                    try {
                        members.put(sender, true);
                        outgoingHistory().edit().putString(id, row.toString()).apply();
                        renderInbox();
                    } catch (org.json.JSONException invalid) {
                        android.util.Log.w("GoTen", "Could not update group receipt", invalid);
                    }
                }
            } else if (row != null && row.optLong(0) == incoming.sender && (encrypted || key.isEmpty()))
                setOutgoingStatus(id, row, "Recipient confirmed");
            return;
        }
        if (incoming.mode == V1Protocol.GROUP && text.startsWith("GTG:")) {
            String[] parts = text.split(":", 4);
            if (parts.length == 4 && parts[1].matches("[0-9a-f]{16}")
                    && (parts[2].equals("*") && encrypted
                        || parts[2].matches("[0-9a-z]{1,10}(,[0-9a-z]{1,10}){0,5}"))
                    && !parts[3].isEmpty()) {
                long local = Long.parseLong(profile.getString("gid", "0"));
                if ((parts[2].equals("*") || Arrays.asList(parts[2].split(",")).contains(Long.toString(local, 36)))
                        && incoming.sender > 0 && incoming.sender <= 0xffffffffffffL
                        && (encrypted || !peerKey.isEmpty()) && receiptsToSend.size() < 100) {
                    receiptsToSend.addLast(new PendingReceipt(incoming.sender, parts[1],
                            encrypted ? null : peerKey));
                }
                incoming = new V1Protocol.Incoming(incoming.sender, incoming.name, parts[3],
                        incoming.mode, incoming.destination);
                text = parts[3];
            }
        }
        if (direct && text.startsWith(REQUEST_RECEIPT)
                && text.length() > 21 && text.charAt(20) == ':'
                && text.substring(4, 20).matches("[0-9a-f]{16}") && incoming.sender > 0
                && incoming.sender <= 0xffffffffffffL) {
            String body = text.substring(21);
            if (encrypted && body.startsWith(SECURE_INVITE)) {
                String[] parts = body.substring(SECURE_INVITE.length()).split(":", -1);
                if (parts.length != 2 || !parts[0].matches("[1-9][0-9]{0,14}")
                        || Long.parseLong(parts[0]) > 0xffffffffffffL || !PrivateMessages.validKey(parts[1])) return;
                String ownerKey = "owner:" + parts[0];
                String sender = Long.toString(incoming.sender);
                String existingOwner = groupKeys().getString(ownerKey, sender);
                String existingKey = groupKeys().getString(parts[0], parts[1]);
                if (!sender.equals(existingOwner) || !parts[1].equals(existingKey)) return;
                if (!groupKeys().edit().putString(ownerKey, sender).putString(parts[0], parts[1]).commit()) return;
                body = GROUP_INVITE + parts[0];
            }
            saveReceiptedIncoming(incoming, body, text.substring(4, 20), encrypted ? key : "");
            return;
        }
        receivedMessages.addFirst(incoming);
        if (receivedMessages.size() > 1000) receivedMessages.removeLast();
        saveMessages();
        onMessageSaved(incoming);
    }

    private void saveReceiptedIncoming(V1Protocol.Incoming incoming, String body, String id, String key) {
        for (V1Protocol.Incoming saved : receivedMessages) {
            if (saved.sender == incoming.sender && saved.receiptId.equals(id)) {
                confirmIncoming(incoming.sender, id, key);
                return;
            }
        }
        V1Protocol.Incoming completed = new V1Protocol.Incoming(incoming.sender, incoming.name, body,
                incoming.mode, incoming.destination, incoming.receivedAt, id);
        receivedMessages.addFirst(completed);
        V1Protocol.Incoming evicted = receivedMessages.size() > 1000 ? receivedMessages.removeLast() : null;
        if (!saveMessages(true)) {
            receivedMessages.removeFirst();
            if (evicted != null) receivedMessages.addLast(evicted);
            return;
        }
        confirmIncoming(incoming.sender, id, key);
        onMessageSaved(completed);
    }

    private void confirmIncoming(long sender, String id, String key) {
        if (sender > 0 && sender <= 0xffffffffffffL && receiptsToSend.size() < 100) {
            receiptsToSend.addLast(new PendingReceipt(sender, id, key));
        }
    }

    private void onMessageSaved(V1Protocol.Incoming incoming) {
        if (rememberNearbyPing(incoming)) renderNearby();
        renderInbox();
        boolean globalMessage = !addressBook().contains(Long.toString(incoming.sender));
        if (globalMessage || !inForeground) notifyIncoming(incoming);
    }

    private SharedPreferences nearbyPeople() {
        return getSharedPreferences("nearby_people", MODE_PRIVATE);
    }

    private boolean rememberNearbyPing(V1Protocol.Incoming incoming) {
        if (!NEARBY_PING.equalsIgnoreCase(incoming.text.trim()) || incoming.sender <= 0 || incoming.sender > 0xffffffffffffL) return false;
        String gid = Long.toString(incoming.sender);
        if (gid.equals(profile.getString("gid", "")) || blockedSenders().contains(gid)) return false;
        String name = incoming.name.trim();
        if (name.isEmpty()) name = "goTenna " + gid;
        nearbyPeople().edit().putString(gid, name).apply();
        return true;
    }

    private void renderNearby() {
        if (nearbyRows == null) return;
        nearbyRows.removeAllViews();
        Map<String, ?> people = nearbyPeople().getAll();
        for (String gid : new TreeSet<>(people.keySet())) {
            if (blockedSenders().contains(gid) || gid.equals(profile.getString("gid", ""))) continue;
            String name = addressBook().getString(gid, String.valueOf(people.get(gid)));
            nearbyRows.addView(label(name + "\n" + gid, 16, WHITE));
            if (addressBook().contains(gid)) {
                nearbyRows.addView(label("Saved contact", 13, MUTED));
                continue;
            }
            Button save = button("Add to contacts");
            save.setContentDescription("Add " + name + " to contacts");
            save.setOnClickListener(view -> {
                if (!addressBook().contains(gid)
                        && !addressBook().edit().putString(gid, name).commit()) {
                    Toast.makeText(this, "Could not save contact. Try again.", Toast.LENGTH_LONG).show();
                    return;
                }
                nearbyPeople().edit().remove(gid).apply();
                contactSearch.setText("");
                showContacts(peopleRows);
                Toast.makeText(this, name + " added to contacts.", Toast.LENGTH_SHORT).show();
            });
            nearbyRows.addView(save);
        }
        if (nearbyRows.getChildCount() == 0) {
            nearbyRows.addView(label("Received pings will appear here.", 15, MUTED));
        }
    }

    private String privateKey(long gid) {
        return getSharedPreferences("private_keys", MODE_PRIVATE).getString(Long.toString(gid), "");
    }

    private String protectDirect(long receiver, String text, String key) {
        try {
            return PrivateMessages.encrypt(key, Long.parseLong(profile.getString("gid", "")), receiver, text);
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalArgumentException("Could not encrypt this direct message", failure);
        }
    }

    private void editPrivateKey(long sender) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setHint("Shared key");
        field.setText(privateKey(sender));
        LinearLayout options = column();
        options.addView(field);
        Button generate = button("Generate a shared key");
        generate.setOnClickListener(view -> field.setText(PrivateMessages.newKey()));
        options.addView(generate);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Direct-message encryption")
                .setMessage("Generate or paste a shared key. Enter the same key on the other phone through a trusted channel.")
                .setView(options).setPositiveButton("Save", null)
                .setNeutralButton("Exchange public keys", (prompt, which) -> exchangePublicKey(sender))
                .setNegativeButton("Cancel", null).show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String key = field.getText().toString().trim();
            if (!key.isEmpty() && !PrivateMessages.validKey(key)) {
                field.setError("Enter a generated 43-character key");
                return;
            }
            getSharedPreferences("private_keys", MODE_PRIVATE).edit()
                    .putString(Long.toString(sender), key).apply();
            dialog.dismiss();
        });
    }

    private void exchangePublicKey(long peerGid) {
        String ownGid = profile.getString("gid", "");
        if (ownGid.isEmpty()) {
            Toast.makeText(this, "Create your local profile first.", Toast.LENGTH_LONG).show();
            return;
        }
        SharedPreferences identity = getSharedPreferences("exchange_identity", MODE_PRIVATE);
        try {
            if (!identity.contains("private")) {
                java.security.KeyPair pair = PrivateMessages.makeIdentity();
                identity.edit().putString("private", PrivateMessages.encodeKey(pair.getPrivate()))
                        .putString("public", PrivateMessages.encodeKey(pair.getPublic())).apply();
            }
        } catch (java.security.GeneralSecurityException failure) {
            Toast.makeText(this, "Could not generate an exchange key.", Toast.LENGTH_LONG).show();
            return;
        }
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("Paste contact's public key");
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(256)});
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Exchange public keys")
                .setMessage("Copy yours and exchange keys in person or through a trusted channel.")
                .setView(input).setPositiveButton("Save contact key", null)
                .setNeutralButton("Copy my public key", null).setNegativeButton("Cancel", null).show();
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view ->
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(
                        "GoTen public key", ownGid + ":" + identity.getString("public", ""))));
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String prefix = peerGid + ":";
            String value = input.getText().toString().trim();
            if (!value.startsWith(prefix)) {
                input.setError("The key must include this contact’s GID");
                return;
            }
            try {
                String shared = PrivateMessages.agree(identity.getString("private", ""), value.substring(prefix.length()),
                        Long.parseLong(ownGid), peerGid);
                getSharedPreferences("private_keys", MODE_PRIVATE).edit().putString(Long.toString(peerGid), shared).apply();
                dialog.dismiss();
            } catch (IllegalArgumentException | java.security.GeneralSecurityException invalid) {
                input.setError("Invalid public key");
            }
        });
    }

    private static final String MESSAGE_CHANNEL = "radio_messages";

    private void configureMessageAlerts() {
        ensureMessageChannel();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 5);
            return;
        }
        Intent settings = new Intent("android.settings.APP_NOTIFICATION_SETTINGS")
                .putExtra("android.provider.extra.APP_PACKAGE", getPackageName());
        if (settings.resolveActivity(getPackageManager()) != null) startActivity(settings);
    }

    private void ensureMessageChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(android.app.NotificationManager.class).createNotificationChannel(
                    new android.app.NotificationChannel(MESSAGE_CHANNEL, "Radio messages",
                            android.app.NotificationManager.IMPORTANCE_DEFAULT));
        }
    }

    private void notifyIncoming(V1Protocol.Incoming incoming) {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        ensureMessageChannel();
        int mode = incoming.mode == -1 ? V1Protocol.DIRECT : incoming.mode;
        long destination = mode == V1Protocol.DIRECT ? incoming.sender : incoming.destination;
        String notificationTag = mode + ":" + destination;
        Intent open = new Intent(this, MainActivity.class).setAction(OPEN_CHAT)
                .setData(Uri.parse("goten://chat/" + mode + "/" + destination))
                .putExtra("mode", mode).putExtra("destination", destination)
                .putExtra("senderName", incoming.name.trim())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        android.app.PendingIntent action = android.app.PendingIntent.getActivity(this, 0, open,
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        android.app.Notification.Builder alert = Build.VERSION.SDK_INT >= 26
                ? new android.app.Notification.Builder(this, MESSAGE_CHANNEL)
                : new android.app.Notification.Builder(this);
        String gid = Long.toString(incoming.sender);
        String radioName = incoming.name.trim();
        String title = addressBook().getString(gid, radioName.isEmpty() ? "goTenna " + gid : radioName);
        String preview = incoming.text.startsWith(PHOTO_MESSAGE) ? "Sent a thumbnail" : incoming.text;
        if (preview.startsWith(VOICE_MESSAGE)) preview = "Sent a voice clip";
        if (NEARBY_PING.equalsIgnoreCase(preview.trim())) preview = "Nearby ping";
        else if (preview.startsWith(PIN_PREFIX)) preview = "Shared a location";
        else if (preview.startsWith(GROUP_INVITE)) preview = "Sent a group invitation";

        android.app.Notification.Builder redacted = Build.VERSION.SDK_INT >= 26
                ? new android.app.Notification.Builder(this, MESSAGE_CHANNEL)
                : new android.app.Notification.Builder(this);
        getSystemService(android.app.NotificationManager.class).notify(notificationTag, 1, alert
                .setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(title)
                .setContentText(preview).setStyle(new android.app.Notification.BigTextStyle().bigText(preview))
                .setCategory(android.app.Notification.CATEGORY_MESSAGE)
                .setVisibility(android.app.Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(redacted.setSmallIcon(android.R.drawable.stat_notify_chat)
                        .setContentTitle("GoTen").setContentText("New radio message").build())
                .setContentIntent(action).setAutoCancel(true).build());
    }

    private SharedPreferences blockedSenders() {
        return getSharedPreferences("blocked", MODE_PRIVATE);
    }

    private void showBlocked() {
        String[] gids = new TreeSet<>(blockedSenders().getAll().keySet()).toArray(new String[0]);
        android.app.AlertDialog.Builder dialog = new android.app.AlertDialog.Builder(this)
                .setTitle("Blocked senders").setNegativeButton("Close", null);
        if (gids.length == 0) dialog.setMessage("No blocked senders.");
        else dialog.setItems(gids, (list, index) -> new android.app.AlertDialog.Builder(this)
                .setMessage("Unblock " + gids[index] + "?")
                .setPositiveButton("Unblock", (confirm, which) -> {
                    blockedSenders().edit().remove(gids[index]).apply();
                    renderInbox();
                }).setNegativeButton("Cancel", null).show());
        dialog.show();
    }

    private boolean messageActions(long sender) {
        String gid = Long.toString(sender);
        new android.app.AlertDialog.Builder(this).setTitle(gid)
                .setItems(new String[]{"Block sender", "Delete received history", "Request location", "Shared encryption key"}, (dialog, choice) -> {
                    if (choice == 0) {
                        blockedSenders().edit().putBoolean(gid, true).apply();
                        renderInbox();
                    } else if (choice == 1) {
                        confirmDeleteHistory(sender);
                    } else if (choice == 2) {
                        composeMessage("Please share your location using GoTen’s Share by radio option.", gid);
                    } else {
                        editPrivateKey(sender);
                    }
                }).show();
        return true;
    }

    private void confirmDeleteHistory(long sender) {
        new android.app.AlertDialog.Builder(this)
                .setMessage("Delete received messages from this sender on this phone?")
                .setPositiveButton("Delete", (dialog, choice) -> {
                    Iterator<V1Protocol.Incoming> messages = receivedMessages.iterator();
                    while (messages.hasNext()) if (messages.next().sender == sender) messages.remove();
                    saveMessages();
                    renderInbox();
                }).setNegativeButton("Cancel", null).show();
    }

    private SharedPreferences outgoingHistory() {
        return getSharedPreferences("outgoing", MODE_PRIVATE);
    }

    private org.json.JSONArray outgoingRow(String id) {
        try {
            return new org.json.JSONArray(outgoingHistory().getString(id, ""));
        } catch (org.json.JSONException missing) {
            return null;
        }
    }

    private void updateOutgoing(String status) {
        String id = pendingMessageId;
        pendingMessageId = null;
        if (id == null) return;
        org.json.JSONArray row = outgoingRow(id);
        GroupInvitation invite = activeGroupInvite;
        if (invite != null && invite.id.equals(id)) {
            activeGroupInvite = null;
            if (!status.equals("Radio accepted") && (row == null || !row.optString(2).equals("Recipient confirmed"))
                    && invite.attempts < 3 && SystemClock.elapsedRealtime() < inviteDeadline) {
                groupInvites.addLast(invite);
                status = "Retrying group invitation";
            }
        }
        if (row != null) setOutgoingStatus(id, row, status);
    }

    private void setOutgoingStatus(String id, org.json.JSONArray row, String status) {
        String previous = row.optString(2);
        if (previous.equals("Recipient confirmed")
                || (previous.equals("Delivered to radio") && !status.equals("Recipient confirmed"))) return;
        try {
            row.put(2, status);
            outgoingHistory().edit().putString(id, row.toString()).apply();
            renderInbox();
        } catch (org.json.JSONException invalid) {
            android.util.Log.w("GoTen", "Could not update outgoing message status", invalid);
        }
    }

    private void restoreMessages() {
        String saved = getSharedPreferences("messages", MODE_PRIVATE).getString("received", "[]");
        try {
            org.json.JSONArray rows = new org.json.JSONArray(saved);
            for (int i = 0; i < rows.length() && i < 1000; i++) {
                org.json.JSONArray row = rows.getJSONArray(i);
                receivedMessages.addLast(new V1Protocol.Incoming(row.getLong(0), row.getString(1), row.getString(2),
                        row.optInt(3, -1), row.optLong(4, 0), row.optLong(5, 0), row.optString(6, "")));
            }
        } catch (org.json.JSONException invalid) {
            android.util.Log.w("GoTen", "Could not restore all saved messages", invalid);
        }
    }

    private void saveMessages() {
        saveMessages(false);
    }

    private boolean saveMessages(boolean durable) {
        org.json.JSONArray rows = new org.json.JSONArray();
        for (V1Protocol.Incoming message : receivedMessages) {
            rows.put(new org.json.JSONArray().put(message.sender).put(message.name).put(message.text)
                    .put(message.mode).put(message.destination).put(message.receivedAt).put(message.receiptId));
        }
        SharedPreferences.Editor update = getSharedPreferences("messages", MODE_PRIVATE).edit()
                .putString("received", rows.toString());
        if (durable) return update.commit();
        update.apply();
        return true;
    }

    private void renderInbox() {
        inbox.removeAllViews();
        globalInbox.removeAllViews();
        SharedPreferences contacts = addressBook();
        Set<Long> shown = new HashSet<>();
        Set<Long> groups = new HashSet<>();

        int globalCount = 0;
        for (V1Protocol.Incoming message : receivedMessages) {
            String gid = Long.toString(message.sender);
            if (blockedSenders().contains(gid)) continue;
            if (message.mode == V1Protocol.GROUP && message.destination > 0) {
                if (groups.add(message.destination)) addChannel("Group " + message.destination,
                        V1Protocol.GROUP, message.destination);
                continue;
            }
            if (contacts.contains(gid)) {
                if (!shown.add(message.sender)) continue;
                String name = contacts.getString(gid, gid);
                Button thread = button(name + "\n" + attachmentPreview(message.text));
                styleButton(thread, false);
                thread.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.START);
                thread.setMaxLines(2);
                thread.setOnClickListener(view -> showThread(message.sender, name));
                thread.setOnLongClickListener(view -> messageActions(message.sender));
                inbox.addView(thread);
            } else if (globalCount++ < 200) {
                addMessage(globalInbox, message);
            }
        }
        for (String id : outgoingHistory().getAll().keySet()) {
            org.json.JSONArray sent = outgoingRow(id);
            if (sent == null) continue;
            long gid = sent.optLong(0);
            if (sent.optInt(4) == V1Protocol.DIRECT && contacts.contains(Long.toString(gid)) && shown.add(gid)) {
                String name = contacts.getString(Long.toString(gid), "");
                inbox.addView(secondaryAction(name, () -> showThread(gid, name)));
            } else if (sent.optInt(4) == V1Protocol.GROUP && gid > 0 && groups.add(gid)) {
                addChannel("Group " + gid, V1Protocol.GROUP, gid);
            }
        }
        if (inbox.getChildCount() == 0) inbox.addView(label("No conversations yet.", 14, MUTED));
        if (refreshConversation != null) refreshConversation.run();
        if (globalInbox.getChildCount() == 0) {
            globalInbox.addView(label("No messages from other senders yet.", 14, MUTED));
        }
    }

    private void addChannel(String name, int mode, long destination) {
        inbox.addView(channelButton(name, mode, destination));
    }

    private Button channelButton(String name, int mode, long destination) {
        Button channel = button(name);
        styleButton(channel, false);
        channel.setOnClickListener(view -> openConversation(name, mode, destination));
        return channel;
    }

    private void showOutgoing() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout rows = column();
        rows.setPadding(dp(20), dp(8), dp(20), dp(8));
        scroll.addView(rows);
        List<org.json.JSONArray> history = new ArrayList<>();
        for (String id : outgoingHistory().getAll().keySet()) {
            org.json.JSONArray row = outgoingRow(id);
            if (row != null) history.add(row);
        }
        Collections.sort(history, (a, b) -> Long.compare(b.optLong(3), a.optLong(3)));
        for (org.json.JSONArray row : history) {
            String gid = row.optString(0);
            String target = row.optInt(4) == V1Protocol.EMERGENCY ? "Emergency broadcast"
                    : row.optLong(0) == 0 ? "Shout" : addressBook().getString(gid, gid);
            String status = row.optString(2);
            rows.addView(label(target + " · " + (status.equals("Sending") && pendingMessageId == null
                    ? "Unconfirmed" : status) + "\n" + attachmentPreview(row.optString(1)), 16, WHITE));
            org.json.JSONObject members = row.optJSONObject(5);
            if (members != null && members.length() > 0) {
                Iterator<String> ids = members.keys();
                while (ids.hasNext()) {
                    String member = ids.next();
                    rows.addView(label(addressBook().getString(member, member) + " · "
                            + (members.optBoolean(member) ? "Confirmed" : "Unconfirmed"), 14, MUTED));
                }
            }
        }
        new android.app.AlertDialog.Builder(this).setTitle("Outgoing history").setView(scroll)
                .setPositiveButton("Close", null).show();
    }

    private void showThread(long sender, String name) {
        openConversation(name, V1Protocol.DIRECT, sender);
    }

    private void openConversation(String name, int mode, long destination) {
        if (openThread != null) openThread.dismiss();
        LinearLayout panel = column();
        panel.setPadding(dp(16), dp(8), dp(16), dp(12));
        if (Build.VERSION.SDK_INT >= 30) {
            panel.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(dp(16) + safe.left, dp(8) + safe.top,
                        dp(16) + safe.right, dp(12) + safe.bottom);
                return insets;
            });
        }
        panel.setBackgroundColor(NAVY);
        panel.setFocusableInTouchMode(true);
        android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.addView(action("Back", dialog::dismiss), new LinearLayout.LayoutParams(-2, -2));
        TextView title = label(name, 20, WHITE);
        title.setPadding(dp(12), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(header);
        threadSharingBanner = newSharingBanner();
        panel.addView(threadSharingBanner);
        refreshSharingBanners();
        ScrollView scroll = new ScrollView(this);
        LinearLayout rows = column();
        scroll.addView(rows);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout composer = new LinearLayout(this);
        composer.setGravity(android.view.Gravity.CENTER_VERTICAL);
        EditText draft = new EditText(this);
        draft.setHint("Message");
        draft.setMaxLines(4);
        if (mode == V1Protocol.DIRECT) {
            Button attach = secondaryAction("+", () -> showAttachmentMenu(destination));
            attach.setContentDescription("Add attachment");
            attach.setTextSize(25);
            composer.addView(attach, new LinearLayout.LayoutParams(dp(48), dp(48)));
        }
        composer.addView(draft, new LinearLayout.LayoutParams(0, -2, 1));
        composer.addView(action("Send", () -> sendDraft(mode, destination, draft,
                () -> draft.setText(""))), new LinearLayout.LayoutParams(-2, -2));
        panel.addView(composer);
        refreshConversation = () -> {
            int previousScroll = scroll.getScrollY();
            boolean followLatest = !scroll.canScrollVertically(1);
            rows.removeAllViews();
            List<Map.Entry<Long, Runnable>> timeline = new ArrayList<>();
            Iterator<V1Protocol.Incoming> history = receivedMessages.descendingIterator();
            while (history.hasNext()) {
                V1Protocol.Incoming item = history.next();
                boolean matches = mode == V1Protocol.DIRECT
                        ? item.sender == destination && (item.mode == mode || item.mode == -1)
                        : item.mode == mode && item.destination == destination;
                if (matches && !blockedSenders().contains(Long.toString(item.sender))) {
                    timeline.add(new java.util.AbstractMap.SimpleImmutableEntry<>(
                            item.receivedAt, () -> {
                                LinearLayout bubble = conversationBubble(rows, false);
                                addMessage(bubble, item, true, mode != V1Protocol.DIRECT);
                            }));
                }
            }
            for (String id : outgoingHistory().getAll().keySet()) {
                org.json.JSONArray item = outgoingRow(id);
                if (item == null || item.optLong(0) != destination || item.optInt(4) != mode) continue;
                timeline.add(new java.util.AbstractMap.SimpleImmutableEntry<>(item.optLong(3), () -> {
                    LinearLayout bubble = conversationBubble(rows, true);
                    String body = item.optString(1);
                    addChatBody(bubble, body, null);
                    addLocationActions(bubble, body);
                    if (body.startsWith(PHOTO_MESSAGE) && !id.equals(photoHistoryId)
                            && !item.optString(2).equals("Recipient confirmed")) {
                        bubble.addView(secondaryAction("Retry photo",
                                () -> retryPhoto(destination, body.substring(PHOTO_MESSAGE.length()), id)));
                    }
                    if (body.startsWith(VOICE_MESSAGE) && !id.equals(photoHistoryId)
                            && !item.optString(2).equals("Recipient confirmed")) {
                        String encodedVoice = body.substring(VOICE_MESSAGE.length());
                        boolean recompress = voicePacketCount(encodedVoice) > VOICE_PACKETS;
                        bubble.addView(secondaryAction(recompress ? "Resend compressed" : "Retry voice",
                                () -> retryVoice(destination, encodedVoice, id)));
                    }
                    String status = item.optString(2);
                    if (status.equals("Sending") && !id.equals(pendingMessageId)) status = "Unconfirmed";
                    if (canRetryText(id, item)) {
                        bubble.addView(secondaryAction("Retry", () -> retryText(id)));
                    }
                    bubble.addView(label(messageTime(item.optLong(3)) + " · " + status, 12, MUTED));
                    org.json.JSONObject members = item.optJSONObject(5);
                    if (members != null && members.length() > 0) {
                        int confirmed = 0;
                        Iterator<String> ids = members.keys();
                        while (ids.hasNext()) {
                            if (members.optBoolean(ids.next())) confirmed++;
                        }
                        bubble.addView(secondaryAction(confirmed + " of " + members.length()
                                + " confirmed", () -> showGroupDeliveries(members)));
                    }
                }));
            }
            Collections.sort(timeline, (left, right) -> Long.compare(left.getKey(), right.getKey()));
            for (Map.Entry<Long, Runnable> entry : timeline) entry.getValue().run();
            if (rows.getChildCount() == 0) rows.addView(label("No messages yet.", 15, MUTED));
            scroll.post(() -> scroll.scrollTo(0, followLatest ? rows.getHeight() : previousScroll));
        };
        refreshConversation.run();
        dialog.setContentView(panel);
        openThread = dialog;
        openThreadMode = mode;
        openThreadDestination = destination;
        dialog.setOnDismissListener(ignored -> {
            if (openThread != dialog) return;
            openThread = null;
            refreshConversation = null;
            threadSharingBanner = null;
        });
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        panel.requestFocus();
        dialog.show();
        panel.requestApplyInsets();
    }

    private void showGroupDeliveries(org.json.JSONObject members) {
        List<String> recipients = new ArrayList<>();
        Iterator<String> gids = members.keys();
        while (gids.hasNext()) {
            String gid = gids.next();
            recipients.add(addressBook().getString(gid, gid)
                    + (members.optBoolean(gid) ? " · Confirmed" : " · Awaiting confirmation"));
        }
        Collections.sort(recipients, String.CASE_INSENSITIVE_ORDER);
        new android.app.AlertDialog.Builder(this).setTitle("Group delivery")
                .setItems(recipients.toArray(new String[0]), null)
                .setPositiveButton("Close", null).show();
    }

    private LinearLayout conversationBubble(LinearLayout rows, boolean outgoing) {
        LinearLayout bubble = column();
        bubble.setBackground(rounded(outgoing ? 0xff2b4264 : PANEL, 16));
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.gravity = outgoing ? android.view.Gravity.END : android.view.Gravity.START;
        params.setMargins(outgoing ? dp(48) : 0, dp(8), outgoing ? 0 : dp(48), 0);
        rows.addView(bubble, params);
        return bubble;
    }

    private String messageTime(long time) {
        return time > 0 ? java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(new java.util.Date(time)) : "";
    }

    private void addMessage(LinearLayout channel, V1Protocol.Incoming incoming) {
        addMessage(channel, incoming, false, true);
    }

    private void addMessage(LinearLayout channel, V1Protocol.Incoming incoming,
                            boolean inThread, boolean showSender) {
        if (incoming.text.startsWith(PHOTO_MESSAGE) || incoming.text.startsWith(VOICE_MESSAGE)) {
            addChatBody(channel, incoming.text, () -> messageActions(incoming.sender));
            if (inThread) channel.addView(label(messageTime(incoming.receivedAt), 12, MUTED));
            return;
        }
        String sender = Long.toString(incoming.sender);
        String name = addressBook().getString(sender, incoming.name.isEmpty() ? sender : incoming.name);
        if (inThread && showSender) channel.addView(label(name, 13, MUTED));
        TextView entry = inThread ? label(incoming.text, 16, WHITE) : label(name + " · " + sender + "\n" + incoming.text, 16, WHITE);
        entry.setOnLongClickListener(view -> messageActions(incoming.sender));
        channel.addView(entry);
        if (inThread) channel.addView(label(messageTime(incoming.receivedAt), 12, MUTED));
        else if (incoming.mode == V1Protocol.DIRECT || incoming.mode == -1) {
            entry.setOnClickListener(view -> showThread(incoming.sender, name));
        }
        if (incoming.text.equals(NEARBY_PING) && !addressBook().contains(sender) && peopleRows != null) {
            Button add = button("Add " + name);
            add.setOnClickListener(view -> editContact(peopleRows, "", name, sender));
            channel.addView(add);
        }
        if (incoming.mode == V1Protocol.DIRECT && incoming.text.startsWith(GROUP_INVITE)) {
            String invitedGroup = incoming.text.substring(GROUP_INVITE.length()).trim();
            if (invitedGroup.matches("[0-9]{1,15}")) {
                long gid = Long.parseLong(invitedGroup);
                if (gid > 0 && gid <= 0xffffffffffffL
                        && groupKeys().contains(invitedGroup)
                        && !getSharedPreferences("groups", MODE_PRIVATE).contains(invitedGroup)) {
                    channel.addView(action("Join group", () -> {
                        if (radioReadyForGroup()) changeGroup(gid, true);
                        else Toast.makeText(this, "Connect a radio or wait for the current command.",
                                Toast.LENGTH_LONG).show();
                    }));
                }
            }
        }
        addLocationActions(channel, incoming.text);
    }

    private void addLocationActions(LinearLayout channel, String message) {
        if (!message.startsWith(PIN_PREFIX)) return;
        String[] pair = message.substring(PIN_PREFIX.length()).split(",", -1);
        if (pair.length != 2) return;
        try {
            Coordinates point = new Coordinates(Double.parseDouble(pair[0]), Double.parseDouble(pair[1]));
            channel.addView(secondaryAction("GoTen offline map", () -> showOfflineMap(point)));
            channel.addView(secondaryAction("Google Maps", () -> openGoogleMaps(point)));
        } catch (IllegalArgumentException invalid) {
            // Keep malformed location messages readable.
        }
    }

    private void showContacts(LinearLayout rows) {
        renderInbox();
        renderNearby();
        renderContactRows(rows);
    }

    private void renderContactRows(LinearLayout rows) {
        rows.removeAllViews();
        String query = contactSearch == null ? "" : contactSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        Map<String, ?> entries = addressBook().getAll();
        List<String> gids = new ArrayList<>(entries.keySet());
        gids.sort((left, right) -> {
            int order = entries.get(left).toString().compareToIgnoreCase(entries.get(right).toString());
            return order == 0 ? left.compareTo(right) : order;
        });
        for (String gid : gids) {
            String name = entries.get(gid).toString();
            if (!name.toLowerCase(Locale.ROOT).contains(query) && !gid.contains(query)) continue;
            Button row = button(name + "\n" + gid);
            row.setOnClickListener(view -> editContact(rows, gid, name));
            rows.addView(row);
        }
    }

    private void editContact(LinearLayout rows, String originalGid, String originalName) {
        editContact(rows, originalGid, originalName, originalGid);
    }

    private void editContact(LinearLayout rows, String originalGid, String originalName, String initialGid) {
        LinearLayout fields = column();
        fields.setPadding(dp(20), 0, dp(20), 0);
        EditText name = new EditText(this);
        name.setSingleLine();
        name.setHint("Screen name");
        name.setText(originalName);
        fields.addView(name);
        EditText gid = new EditText(this);
        gid.setSingleLine();
        gid.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        gid.setHint("GoTen radio ID (GID)");
        gid.setText(initialGid);
        fields.addView(gid);
        android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(this)
                .setTitle(originalGid.isEmpty() ? "Add contact" : "Edit contact")
                .setView(fields).setPositiveButton("Save", null).setNegativeButton("Cancel", null);
        if (!originalGid.isEmpty()) {
            builder.setNeutralButton("Delete", (dialog, which) -> {
                addressBook().edit().remove(originalGid).apply();
                showContacts(rows);
            });
        }
        android.app.AlertDialog dialog = builder.show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String nickname = name.getText().toString().trim();
            String address = gid.getText().toString().trim();
            if (nickname.isEmpty()) {
                name.setError("Enter a screen name");
                return;
            }
            if (!address.matches("9[0-9]{13}") && !address.matches("[1-9][0-9]{6,12}")) {
                gid.setError("Enter a valid goTenna GID");
                return;
            }
            if (!address.equals(originalGid) && addressBook().contains(address)) {
                gid.setError("A contact already uses this GID");
                return;
            }
            SharedPreferences.Editor edit = addressBook().edit();
            if (!originalGid.isEmpty() && !originalGid.equals(address)) edit.remove(originalGid);
            if (!edit.putString(address, nickname).commit()) {
                Toast.makeText(this, "Could not save contact. Try again.", Toast.LENGTH_LONG).show();
                return;
            }
            dialog.dismiss();
            contactSearch.setText("");
            showContacts(rows);
            Toast.makeText(this, nickname + " saved to contacts.", Toast.LENGTH_SHORT).show();
        });
    }

    private void locate() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 2);
            return;
        }
        LocationManager manager = getSystemService(LocationManager.class);
        if (manager == null || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            Toast.makeText(this, "Turn on location to get a GPS fix.", Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            Toast.makeText(this, "Getting GPS coordinates…", Toast.LENGTH_SHORT).show();
            manager.getCurrentLocation(LocationManager.GPS_PROVIDER, null, getMainExecutor(), this::showFix);
        } else {
            showFix(manager.getLastKnownLocation(LocationManager.GPS_PROVIDER));
        }
    }

    private void showFix(Location fix) {
        if (isFinishing() || isDestroyed()) return;
        if (fix == null) {
            Toast.makeText(this, "No GPS fix available. Try again outside.", Toast.LENGTH_LONG).show();
            return;
        }
        Coordinates point = new Coordinates(fix.getLatitude(), fix.getLongitude());
        showCoordinates(point, android.text.format.DateFormat.getTimeFormat(this)
                .format(new Date(fix.getTime())), true);
    }

    private void showCoordinates(Coordinates point, String time, boolean shareable) {
        LinearLayout panel = column();
        panel.setPadding(dp(20), dp(8), dp(20), dp(8));
        panel.addView(label(time.isEmpty() ? point.text() : point.text() + "\n" + time, 16, WHITE));
        Button offline = button("View offline map");
        offline.setOnClickListener(view -> showOfflineMap(point));
        panel.addView(offline);
        Button savePin = button("Save pin");
        savePin.setOnClickListener(view -> editSavedPin(point, "", ""));
        panel.addView(savePin);
        new android.app.AlertDialog.Builder(this)
                .setTitle("GPS coordinates")
                .setView(panel)
                .setPositiveButton("Open in Google Maps", (dialog, which) -> openGoogleMaps(point))
                .setNeutralButton("Copy coordinates", (dialog, which) ->
                        getSystemService(ClipboardManager.class)
                                .setPrimaryClip(ClipData.newPlainText("GPS coordinates", point.text())))
                .setNegativeButton(shareable ? "Share by radio" : "Close",
                        shareable ? (dialog, which) -> composeMessage(PIN_PREFIX + point.text()) : null)
                .show();
    }

    private void openGoogleMaps(Coordinates point) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(point.googleMapsGeoUri()))
                    .setPackage("com.google.android.apps.maps"));
        } catch (ActivityNotFoundException unavailable) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(point.googleMapsUrl())));
            } catch (ActivityNotFoundException noBrowser) {
                Toast.makeText(this, "Google Maps is unavailable. Use the GoTen offline map.",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private SharedPreferences savedPins() {
        return getSharedPreferences("pins", MODE_PRIVATE);
    }

    private void startTrip() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 4);
            return;
        }
        LocationManager manager = getSystemService(LocationManager.class);
        if (manager == null || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            Toast.makeText(this, "Enable GPS to record a trip.", Toast.LENGTH_LONG).show();
            return;
        }
        activeTrip = Long.toString(System.currentTimeMillis());
        tripPoints = new org.json.JSONArray();
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10000, 5, tripListener);
        tripButton.setText("Stop recording trip");
    }

    private void stopTrip() {
        if (activeTrip == null) return;
        activeTrip = null;
        getSystemService(LocationManager.class).removeUpdates(tripListener);
        tripPoints = null;
        tripButton.setText("Start recording trip");
    }

    private void showTrips() {
        SharedPreferences store = getSharedPreferences("trips", MODE_PRIVATE);
        List<String> ids = new ArrayList<>(store.getAll().keySet());
        ids.sort(Collections.reverseOrder());
        ScrollView scroll = new ScrollView(this);
        LinearLayout rows = column();
        scroll.addView(rows);
        for (String id : ids) {
            try {
                org.json.JSONArray points = new org.json.JSONArray(store.getString(id, "[]"));
                if (points.length() == 0) continue;
                String date = android.text.format.DateFormat.format("MMM d, yyyy HH:mm",
                        Long.parseLong(id)).toString();
                Button row = button(date + " · " + points.length() + " points");
                row.setOnClickListener(view -> showTripPoints(date, points));
                rows.addView(row);
            } catch (org.json.JSONException | NumberFormatException invalid) {
                android.util.Log.w("GoTen", "Could not load trip", invalid);
            }
        }
        if (rows.getChildCount() == 0) rows.addView(label("No recorded trips.", 16, MUTED));
        new android.app.AlertDialog.Builder(this).setTitle("Saved trips").setView(scroll)
                .setPositiveButton("Close", null).show();
    }

    private void showTripPoints(String title, org.json.JSONArray points) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout rows = column();
        scroll.addView(rows);
        rows.addView(label(tripSummary(points), 16, WHITE));
        List<org.mapsforge.core.model.LatLong> route = new ArrayList<>();
        for (int i = 0; i < points.length(); i++) {
            org.json.JSONArray point = points.optJSONArray(i);
            if (point == null) continue;
            try {
                Coordinates coordinates = new Coordinates(point.getDouble(0), point.getDouble(1));
                route.add(new org.mapsforge.core.model.LatLong(coordinates.latitude, coordinates.longitude));
                String time = android.text.format.DateFormat.getTimeFormat(this).format(new Date(point.getLong(2)));
                Button row = button(time + " · " + coordinates.text());
                row.setOnClickListener(view -> showCoordinates(coordinates, time, true));
                rows.addView(row);
            } catch (org.json.JSONException | IllegalArgumentException invalid) {
                android.util.Log.w("GoTen", "Could not load trip point", invalid);
            }
        }
        if (!route.isEmpty()) {
            Button mapRoute = button("Show route on offline map");
            mapRoute.setOnClickListener(view -> {
                org.mapsforge.core.model.LatLong first = route.get(0);
                showOfflineMap(new Coordinates(first.latitude, first.longitude), route, false);
            });
            rows.addView(mapRoute, 1);
        }
        new android.app.AlertDialog.Builder(this).setTitle(title).setView(scroll)
                .setPositiveButton("Close", null).show();
    }

    private String tripSummary(org.json.JSONArray points) {
        double distance = 0;
        double climb = 0;
        double peak = 0;
        double lowAltitude = Double.POSITIVE_INFINITY;
        double highAltitude = Double.NEGATIVE_INFINITY;
        boolean elevationAvailable = false;
        long start = -1, end = -1;
        org.json.JSONArray previous = null;
        float[] meters = new float[1];
        for (int i = 0; i < points.length(); i++) {
            org.json.JSONArray point = points.optJSONArray(i);
            if (point == null) continue;
            double latitude = point.optDouble(0);
            double longitude = point.optDouble(1);
            long time = point.optLong(2, -1);
            if (!Double.isFinite(latitude) || Math.abs(latitude) > 90
                    || !Double.isFinite(longitude) || Math.abs(longitude) > 180
                    || time < 0 || (previous != null && time <= end)) continue;
            double altitude = point.optDouble(3);
            if (Double.isFinite(altitude)) {
                lowAltitude = Math.min(lowAltitude, altitude);
                highAltitude = Math.max(highAltitude, altitude);
            }
            end = time;
            if (start < 0) start = end;
            if (previous != null) {
                Location.distanceBetween(previous.optDouble(0), previous.optDouble(1),
                        point.optDouble(0), point.optDouble(1), meters);
                distance += meters[0];
                long elapsed = end - previous.optLong(2);
                if (elapsed > 0) peak = Math.max(peak, meters[0] * 1000.0 / elapsed);
                double gain = point.optDouble(3) - previous.optDouble(3);
                if (Double.isFinite(gain)) {
                    elevationAvailable = true;
                    climb += Math.max(0, gain);
                }
            }
            previous = point;
        }
        long seconds = Math.max(0, end - start) / 1000;
        String elevation = Double.isFinite(lowAltitude)
                ? String.format(Locale.US, "Elevation %.0f–%.0f ft", lowAltitude * 3.28084, highAltitude * 3.28084)
                : "Elevation unavailable";
        return String.format(Locale.US, "Duration %d:%02d:%02d\nDistance %.2f mi\nAverage %.1f mph · Peak %.1f mph\n%s",
                seconds / 3600, seconds / 60 % 60, seconds % 60, distance / 1609.344,
                seconds > 0 ? distance / seconds * 2.236936 : 0, peak * 2.236936,
                elevationAvailable ? String.format(Locale.US, "Elevation gain %.0f ft", climb * 3.28084)
                        : "Elevation gain unavailable") + "\n" + elevation;
    }

    private void editSavedPin(Coordinates point, String id, String previousName) {
        EditText name = new EditText(this);
        name.setSingleLine();
        name.setHint("Pin name");
        name.setText(previousName);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(id.isEmpty() ? "Save pin" : "Rename pin").setView(name)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null).show();
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String label = name.getText().toString().trim();
            if (label.isEmpty()) {
                name.setError("Enter a pin name");
                return;
            }
            org.json.JSONArray pin = new org.json.JSONArray().put(label)
                    .put(Double.toString(point.latitude)).put(Double.toString(point.longitude));
            String pinId = id.isEmpty() ? UUID.randomUUID().toString() : id;
            savedPins().edit().putString(pinId, pin.toString()).apply();
            dialog.dismiss();
        });
    }

    private void showSavedPins() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout rows = column();
        rows.setPadding(dp(20), dp(8), dp(20), dp(8));
        scroll.addView(rows);
        for (String id : new TreeSet<>(savedPins().getAll().keySet())) {
            try {
                org.json.JSONArray pin = new org.json.JSONArray(savedPins().getString(id, ""));
                String name = pin.getString(0);
                Coordinates point = new Coordinates(pin.getDouble(1), pin.getDouble(2));
                Button row = button(name + "\n" + point.text());
                row.setOnClickListener(view -> showCoordinates(point, name, true));
                row.setOnLongClickListener(view -> {
                    new android.app.AlertDialog.Builder(this).setTitle(name)
                            .setItems(new String[]{"Rename", "Delete"}, (actions, choice) -> {
                                if (choice == 0) editSavedPin(point, id, name);
                                else new android.app.AlertDialog.Builder(this).setMessage("Delete this saved pin?")
                                        .setPositiveButton("Delete", (confirm, which) -> {
                                            savedPins().edit().remove(id).apply();
                                            rows.removeView(row);
                                        }).setNegativeButton("Cancel", null).show();
                            }).show();
                    return true;
                });
                rows.addView(row);
            } catch (org.json.JSONException | IllegalArgumentException invalid) {
                android.util.Log.w("GoTen", "Could not load saved pin", invalid);
            }
        }
        if (rows.getChildCount() == 0) rows.addView(label("No saved pins.", 16, MUTED));
        new android.app.AlertDialog.Builder(this).setTitle("Saved pins").setView(scroll)
                .setPositiveButton("Close", null).show();
    }

    private java.io.File mapFile() { return new java.io.File(getFilesDir(), "offline.mbtiles"); }

    private static final String[] MAP_REGIONS = {
        "US|United States overview", "AL|Alabama", "AK|Alaska", "AZ|Arizona", "AR|Arkansas",
        "CA|California", "CO|Colorado", "CT|Connecticut", "DE|Delaware", "DC|District of Columbia",
        "FL|Florida", "GA|Georgia", "HI|Hawaii", "ID|Idaho", "IL|Illinois", "IN|Indiana",
        "IA|Iowa", "KS|Kansas", "KY|Kentucky", "LA|Louisiana", "ME|Maine", "MD|Maryland",
        "MA|Massachusetts", "MI|Michigan", "MN|Minnesota", "MS|Mississippi", "MO|Missouri",
        "MT|Montana", "NE|Nebraska", "NV|Nevada", "NH|New Hampshire", "NJ|New Jersey",
        "NM|New Mexico", "NY|New York", "NC|North Carolina", "ND|North Dakota", "OH|Ohio",
        "OK|Oklahoma", "OR|Oregon", "PA|Pennsylvania", "RI|Rhode Island", "SC|South Carolina",
        "SD|South Dakota", "TN|Tennessee", "TX|Texas", "UT|Utah", "VT|Vermont",
        "VA|Virginia", "WA|Washington", "WV|West Virginia", "WI|Wisconsin", "WY|Wyoming"
    };

    private static final String MAPSFORGE_MIRROR =
            "https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/maps/v5/";

    private java.io.File regionFile(String code) {
        return new java.io.File(getFilesDir(), "map-" + code.toLowerCase(Locale.ROOT) + ".map");
    }

    private void showUsMapPacks() {
        String[] labels = new String[MAP_REGIONS.length];
        for (int i = 0; i < MAP_REGIONS.length; i++) {
            String[] region = MAP_REGIONS[i].split("\\|", 2);
            String name = region[0].equals("US") ? "World overview (includes U.S.)" : region[1];
            labels[i] = name + (regionFile(region[0]).isFile() ? " · Downloaded"
                    : region[0].equals("US") ? " · Included" : "");
        }
        new android.app.AlertDialog.Builder(this).setTitle("U.S. offline maps")
                .setItems(labels, (dialog, choice) -> {
                    String[] region = MAP_REGIONS[choice].split("\\|", 2);
                    confirmRegionDownload(region[0], region[1]);
                })
                .setNegativeButton("Close", null).show();
    }

    private void confirmRegionDownload(String code, String name) {
        String slug = code.equals("AK") ? "alaska-1" : name.toLowerCase(Locale.ROOT).replace(' ', '-');
        String path = code.equals("US") ? "world/world.map" : "north-america/us/" + slug + ".map";
        boolean installed = regionFile(code).isFile();
        new android.app.AlertDialog.Builder(this)
                .setTitle(code.equals("US") ? "World overview" : name)
                .setMessage("Download from the Mapsforge university mirror. Detailed state maps can be hundreds of megabytes.")
                .setPositiveButton(installed ? "Download again" : "Download", (dialog, which) ->
                        downloadMap(MAPSFORGE_MIRROR + path, regionFile(code), false))
                .setNegativeButton("Cancel", null).show();
    }

    private void showOfflineMap(Coordinates pin) {
        showOfflineMap(pin, null, false);
    }

    private void showOfflineMap(Coordinates pin, List<org.mapsforge.core.model.LatLong> route, boolean browsing) {
        org.mapsforge.map.android.view.MapView vector = VectorMap.open(this, regionFile("custom"), pin, (byte) 14);
        for (String entry : MAP_REGIONS) {
            if (vector != null) break;
            String code = entry.substring(0, 2);
            if (!code.equals("US")) vector = VectorMap.open(this, regionFile(code), pin, (byte) 14);
        }
        if (vector == null) {
            OfflineMap custom = new OfflineMap(this, mapFile(), pin);
            if (custom.hasCoverage()) {
                LinearLayout panel = column();
                panel.addView(custom, new LinearLayout.LayoutParams(-1, dp(300)));
                new android.app.AlertDialog.Builder(this).setTitle(pin.text()).setView(panel)
                        .setPositiveButton("Close", null).show();
                return;
            }
            java.io.File downloaded = regionFile("US");
            vector = VectorMap.open(this, downloaded.isFile() ? downloaded : bundledOverview(), pin, (byte) 7);
        }
        if (vector != null) {
            if (browsing) vector.setZoomLevel((byte) 4);
            if (route != null && route.size() > 1) {
                org.mapsforge.map.android.graphics.AndroidGraphicFactory graphics =
                        org.mapsforge.map.android.graphics.AndroidGraphicFactory.INSTANCE;
                org.mapsforge.core.graphics.Paint paint = graphics.createPaint();
                paint.setColor(0xffff7b24);
                paint.setStrokeWidth(5);
                paint.setStyle(org.mapsforge.core.graphics.Style.STROKE);
                org.mapsforge.map.layer.overlay.Polyline line =
                        new org.mapsforge.map.layer.overlay.Polyline(paint, graphics);
                line.setPoints(route);
                vector.getLayerManager().getLayers().add(line);
            }
            LinearLayout content = column();
            content.addView(vector, new LinearLayout.LayoutParams(-1, dp(360)));
            content.addView(label("© OpenStreetMap contributors · Mapsforge", 12, MUTED));
            org.mapsforge.map.android.view.MapView opened = vector;
            new android.app.AlertDialog.Builder(this).setTitle(browsing ? "Offline map" : pin.text()).setView(content)
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Use map center", (dialog, which) -> {
                        org.mapsforge.core.model.LatLong center = opened.getModel().mapViewPosition.getCenter();
                        showCoordinates(new Coordinates(center.latitude, center.longitude), "", true);
                    }).setOnDismissListener(dialog -> opened.destroyAll()).show();
            return;
        }
        LinearLayout panel = column();
        panel.addView(label("No offline map covers this pin.", 16, WHITE));
        new android.app.AlertDialog.Builder(this).setTitle(pin.text()).setView(panel)
                .setPositiveButton("Close", null).show();
    }

    private java.io.File bundledOverview() {
        android.util.AtomicFile asset = new android.util.AtomicFile(
                new java.io.File(getFilesDir(), "bundled-world-2026.map"));
        if (asset.getBaseFile().isFile()) return asset.getBaseFile();
        java.io.FileOutputStream output = null;
        try (java.io.InputStream input = getAssets().open("world.map")) {
            output = asset.startWrite();
            byte[] buffer = new byte[32768];
            for (int count; (count = input.read(buffer)) != -1;) output.write(buffer, 0, count);
            asset.finishWrite(output);
        } catch (java.io.IOException failure) {
            if (output != null) asset.failWrite(output);
            android.util.Log.w("GoTen", "Could not prepare built-in map", failure);
        }
        return asset.getBaseFile();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PHOTO_REQUEST) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                previewPhoto(data.getData(), photoRecipient);
            }
            return;
        }
        if (request == 9) {
            if (result == RESULT_OK && data != null && data.getData() != null) importTerrain(data.getData());
            return;
        }
        if (request == 8) {
            if (result == RESULT_OK && data != null && data.getData() != null) importPhoneContact(data.getData());
            return;
        }
        if ((request != 3 && request != 6) || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        installMap(() -> getContentResolver().openInputStream(uri), null,
                request == 6 ? regionFile("custom") : mapFile());
    }

    private void searchPlaces() {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("City or town, e.g. Glendale CA");
        android.app.AlertDialog search = new android.app.AlertDialog.Builder(this).setTitle("Find a U.S. place")
                .setView(input).setPositiveButton("Search", null).setNegativeButton("Cancel", null).show();
        search.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String query = input.getText().toString().trim();
            if (query.length() < 2) {
                input.setError("Enter at least two characters");
                return;
            }
            search.dismiss();
            new Thread(() -> {
                try {
                    List<PlaceSearch.Result> results = PlaceSearch.find(getAssets().open("places.zip"), query);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        android.app.AlertDialog.Builder result = new android.app.AlertDialog.Builder(this)
                                .setTitle("Offline place results").setNegativeButton("Close", null);
                        if (results.isEmpty()) result.setMessage("No matches. Try the town name and state abbreviation.");
                        else {
                            String[] names = new String[results.size()];
                            for (int i = 0; i < results.size(); i++) names[i] = results.get(i).name;
                            result.setItems(names, (dialog, which) -> showCoordinates(
                                    results.get(which).point, results.get(which).name, true));
                        }
                        result.show();
                    });
                } catch (java.io.IOException unavailable) {
                    runOnUiThread(() -> Toast.makeText(this, "Offline place index unavailable.", Toast.LENGTH_LONG).show());
                }
            }, "offline-place-search").start();
        });
    }

    private boolean checkingForUpdates;

    private void checkForUpdates() {
        if (checkingForUpdates) return;
        checkingForUpdates = true;
        Toast.makeText(this, "Checking GitHub for updates…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String available = null;
            String message;
            try {
                String installed = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                available = AppUpdates.newerVersion(installed);
                message = available == null ? "You have the latest GoTen version ("
                        + installed + ")." : "GoTen " + available + " is available on GitHub.";
            } catch (java.io.FileNotFoundException e) {
                message = "GoTen’s public releases are not available on GitHub yet.";
            } catch (Exception e) {
                message = "Could not check GitHub. Check your connection and try again.";
            }
            final String result = message;
            final boolean hasUpdate = available != null;
            runOnUiThread(() -> {
                checkingForUpdates = false;
                if (isFinishing() || isDestroyed()) return;
                android.app.AlertDialog.Builder dialog = new android.app.AlertDialog.Builder(this)
                        .setTitle("GoTen updates").setMessage(result).setPositiveButton("OK", null);
                if (hasUpdate) dialog.setNeutralButton("Open GitHub", (prompt, which) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdates.RELEASES)));
                    } catch (ActivityNotFoundException e) {
                        Toast.makeText(this, "No browser is available.", Toast.LENGTH_SHORT).show();
                    }
                });
                dialog.show();
            });
        }, "goten-update-check").start();
    }

    private void showTerrainSettings() {
        SharedPreferences settings = getSharedPreferences("map_settings", MODE_PRIVATE);
        new android.app.AlertDialog.Builder(this).setTitle("Terrain shading")
                .setMessage("Import elevation tiles (.hgt) for your area. Shading works offline on detailed vector maps.")
                .setPositiveButton("Import elevation tile", (dialog, which) -> startActivityForResult(
                        new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), 9))
                .setNeutralButton(settings.getBoolean("hillshade", false) ? "Turn off" : "Turn on", (dialog, which) ->
                        settings.edit().putBoolean("hillshade", !settings.getBoolean("hillshade", false)).apply())
                .setNegativeButton("Close", null).show();
    }

    private void importTerrain(Uri uri) {
        new Thread(() -> {
            String message;
            try (android.database.Cursor info = getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (info == null || !info.moveToFirst()) throw new java.io.IOException("Cannot read tile name");
                String name = info.getString(0);
                if (name == null || !name.matches("(?i)[NS]\\d{2}[EW]\\d{3}\\.hgt")) {
                    throw new java.io.IOException("Choose a named .hgt tile such as N34W119.hgt");
                }
                java.io.File folder = new java.io.File(getFilesDir(), "terrain");
                if (!folder.isDirectory() && !folder.mkdirs()) throw new java.io.IOException("Cannot create terrain folder");
                java.io.File tile = new java.io.File(folder, name.substring(0, 7).toUpperCase(Locale.ROOT) + ".hgt");
                android.util.AtomicFile safe = new android.util.AtomicFile(tile);
                try (java.io.InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new java.io.IOException("Cannot read elevation tile");
                    java.io.FileOutputStream output = safe.startWrite();
                    try {
                        long bytes = 0;
                        byte[] buffer = new byte[65536];
                        for (int n; (n = input.read(buffer)) != -1;) {
                            bytes += n;
                            if (bytes > 25934402) throw new java.io.IOException("Unsupported elevation tile size");
                            output.write(buffer, 0, n);
                        }
                        if (bytes != 2884802 && bytes != 25934402) throw new java.io.IOException("Incomplete elevation tile");
                        safe.finishWrite(output);
                    } catch (java.io.IOException | RuntimeException failure) {
                        safe.failWrite(output);
                        throw failure;
                    }
                }
                getSharedPreferences("map_settings", MODE_PRIVATE).edit().putBoolean("hillshade", true).apply();
                message = "Elevation tile ready offline.";
            } catch (java.io.IOException | RuntimeException invalid) {
                message = "Terrain import failed. " + invalid.getMessage();
            }
            String feedback = message;
            runOnUiThread(() -> Toast.makeText(this, feedback, Toast.LENGTH_LONG).show());
        }, "offline-terrain-import").start();
    }

    private void importPhoneContact(Uri uri) {
        String displayName = android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME;
        try (android.database.Cursor picked = getContentResolver().query(uri, new String[]{displayName},
                null, null, null)) {
            if (picked != null && picked.moveToFirst()) {
                String name = picked.getString(0);
                editContact(peopleRows, "", name == null ? "" : name);
                Toast.makeText(this, "Enter this person's GoTen radio ID (GID).", Toast.LENGTH_LONG).show();
                return;
            }
        } catch (RuntimeException unavailable) {
            android.util.Log.w("GoTen", "Could not read the selected contact", unavailable);
        }
        Toast.makeText(this, "Could not open the selected contact.", Toast.LENGTH_LONG).show();
    }

    private void enterMapUrl() {
        SharedPreferences sources = getSharedPreferences("map_sources", MODE_PRIVATE);
        String[] saved = new TreeSet<>(sources.getAll().keySet()).toArray(new String[0]);
        if (saved.length != 0) {
            new android.app.AlertDialog.Builder(this).setTitle("Offline map sources")
                    .setItems(saved, (dialog, choice) -> downloadMap(saved[choice]))
                    .setPositiveButton("Add source", (dialog, which) -> promptMapUrl())
                    .setNegativeButton("Close", null).show();
        } else {
            promptMapUrl();
        }
    }

    private void promptMapUrl() {
        EditText url = new EditText(this);
        url.setSingleLine(true);
        url.setHint("HTTPS address of raster .mbtiles file");
        new android.app.AlertDialog.Builder(this).setTitle("Download offline map").setView(url)
                .setPositiveButton("Download", (dialog, which) -> {
                    String address = url.getText().toString().trim();
                    downloadMap(address);
                }).setNegativeButton("Cancel", null).show();
    }

    private TextView mapStatus;
    private boolean mapTransferActive;
    private long mapBytesExpected;

    private void downloadMap(String address) {
        downloadMap(address, mapFile(), true);
    }

    private void downloadMap(String address, java.io.File target, boolean saveSource) {
        if (Build.VERSION.SDK_INT >= 33 && !getPreferences(MODE_PRIVATE).getBoolean("asked_map_alerts", false)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_map_alerts", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 5);
        }
        installMap(() -> openMapDownload(address), saveSource ? address : null, target, true);
    }

    private java.io.InputStream openMapDownload(String address) throws java.io.IOException {
        java.net.URL url = new java.net.URL(address);
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (!url.getProtocol().equals("https")) throw new java.io.IOException("An HTTPS link is required");
            javax.net.ssl.HttpsURLConnection http = (javax.net.ssl.HttpsURLConnection) url.openConnection();
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(15000);
            http.setReadTimeout(30000);
            int status = http.getResponseCode();
            if (status >= 300 && status < 400) {
                String next = http.getHeaderField("Location");
                http.disconnect();
                if (next == null) throw new java.io.IOException("Map server sent an empty redirect");
                url = new java.net.URL(url, next);
                continue;
            }
            if (status != 200) {
                http.disconnect();
                throw new java.io.IOException("Map server returned HTTP " + status);
            }
            mapBytesExpected = http.getContentLengthLong();
            return new java.io.FilterInputStream(http.getInputStream()) {
                @Override public void close() throws java.io.IOException {
                    try { super.close(); } finally { http.disconnect(); }
                }
            };
        }
        throw new java.io.IOException("Too many map-server redirects");
    }

    private interface MapInput {
        java.io.InputStream open() throws java.io.IOException;
    }

    private void installMap(MapInput source) {
        installMap(source, null);
    }

    private void installMap(MapInput source, String address) {
        installMap(source, address, mapFile());
    }

    private void installMap(MapInput source, String address, java.io.File target) {
        installMap(source, address, target, false);
    }

    private void installMap(MapInput source, String address, java.io.File target, boolean remote) {
        if (mapTransferActive) {
            Toast.makeText(this, "A map transfer is already running.", Toast.LENGTH_SHORT).show();
            return;
        }
        mapTransferActive = true;
        mapBytesExpected = -1;
        reportMapTransfer(remote ? "Connecting to map server…" : "Importing map…", 0, -1, false, remote);
        new Thread(() -> {
            String message;
            java.io.File staged = null;
            try {
                staged = java.io.File.createTempFile("map-import-", ".mbtiles", getFilesDir());
                try (java.io.InputStream input = source.open();
                     java.io.FileOutputStream output = new java.io.FileOutputStream(staged)) {
                    if (input == null) throw new java.io.IOException("Map unavailable");
                    byte[] buffer = new byte[65536];
                    long bytes = 0;
                    long lastUpdate = 0;
                    for (int count; (count = input.read(buffer)) != -1;) {
                        output.write(buffer, 0, count);
                        bytes += count;
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (now - lastUpdate < 750) continue;
                        lastUpdate = now;
                        long received = bytes;
                        long expected = mapBytesExpected;
                        String progress = String.format(Locale.ROOT, "%.1f MB received", received / 1000000.0);
                        runOnUiThread(() -> reportMapTransfer(progress, received, expected, false, remote));
                    }
                    if (mapBytesExpected > 0 && bytes != mapBytesExpected) {
                        throw new java.io.IOException("Download ended early");
                    }
                }
                if (target.getName().endsWith(".map")) VectorMap.validate(staged);
                else try (android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase
                        .openDatabase(staged.getPath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
                     android.database.Cursor sample = db.rawQuery("SELECT tile_data FROM tiles LIMIT 1", null)) {
                    if (!sample.moveToFirst()) throw new java.io.IOException("Empty map");
                    byte[] tile = sample.getBlob(0);
                    android.graphics.BitmapFactory.Options image = new android.graphics.BitmapFactory.Options();
                    image.inJustDecodeBounds = true;
                    android.graphics.BitmapFactory.decodeByteArray(tile, 0, tile.length, image);
                    if (image.outWidth <= 0) throw new java.io.IOException("Raster tiles required");
                }
                if (!staged.renameTo(target)) throw new java.io.IOException("Could not install map");
                if (address != null) getSharedPreferences("map_sources", MODE_PRIVATE).edit()
                        .putBoolean(address, true).apply();
                message = "Map ready to use offline.";
            } catch (java.io.IOException | RuntimeException invalid) {
                message = "Map failed. " + (invalid.getMessage() == null ? "Try again." : invalid.getMessage());
            } finally {
                if (staged != null) staged.delete();
            }
            String feedback = message;
            runOnUiThread(() -> {
                mapTransferActive = false;
                reportMapTransfer(feedback, 0, 0, true, remote);
                if (!isDestroyed()) Toast.makeText(this, feedback, Toast.LENGTH_LONG).show();
            });
        }, "offline-map-import").start();
    }

    private void reportMapTransfer(String message, long bytes, long total, boolean done, boolean remote) {
        if (!isDestroyed()) mapStatus.setText(message);
        if (!remote || (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)) return;
        android.app.NotificationManager notifications = getSystemService(android.app.NotificationManager.class);
        String channel = "map_downloads";
        if (Build.VERSION.SDK_INT >= 26) notifications.createNotificationChannel(
                new android.app.NotificationChannel(channel, "Map downloads", android.app.NotificationManager.IMPORTANCE_LOW));
        android.app.Notification.Builder update = Build.VERSION.SDK_INT >= 26
                ? new android.app.Notification.Builder(this, channel) : new android.app.Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        update.setSmallIcon(done ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_sys_download)
                .setContentTitle("GoTen offline map").setContentText(message).setOnlyAlertOnce(true)
                .setContentIntent(android.app.PendingIntent.getActivity(this, 2, open, android.app.PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(!done).setAutoCancel(done);
        if (!done) update.setProgress(100, total > 0 ? (int) Math.min(100, bytes * 100.0 / total) : 0, total <= 0);
        notifications.notify(43, update.build());
    }

    private void scan() {
        String[] permissions = Build.VERSION.SDK_INT >= 31
            ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
            : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        for (String permission : permissions) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(permissions, 1);
                return;
            }
        }
        if (adapter == null || !adapter.isEnabled()) {
            state.setText("Turn on Bluetooth to scan.");
            return;
        }
        stopScan();
        closeConnection();
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            state.setText("Bluetooth scanning is unavailable.");
            return;
        }
        results.removeAllViews();
        seen.clear();
        state.setText("Looking for original goTenna radios…");
        scanButton.setEnabled(false);
        ScanFilter filter = new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SERVICE)).build();
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        scanning = true;
        scanner.startScan(Collections.singletonList(filter), settings, discovery);
        handler.postDelayed(scanTimeout, 12000);
    }

    private final Runnable scanTimeout = () -> {
        stopScan();
        state.setText(seen.isEmpty() ? "No v1 found. Disconnect the old app and scan again." : "Select a radio to connect.");
    };

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 11) {
            if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED)
                Toast.makeText(this, "Microphone enabled. Open Voice burst to record.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (request == 7) return;
        if (request == 5) {
            updateConnectionStatus();
            return;
        }
        if (request == 4) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startTrip();
            return;
        }
        if (request == 2) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) locate();
            else Toast.makeText(this, "GPS coordinates require precise location permission.", Toast.LENGTH_LONG).show();
            return;
        }
        if (request != 1) return;
        for (String permission : permissions) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                state.setText("Bluetooth scanning requires permission.");
                return;
            }
        }
        scan();
    }

    private final ScanCallback discovery = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult result) {
            handler.post(() -> {
                if (!scanning) return;
                BluetoothDevice device = result.getDevice();
                String address = device.getAddress();
                if (!seen.add(address)) return;
                Button row = button("Connect • " + address.substring(address.length() - 8));
                row.setOnClickListener(view -> connect(device));
                results.addView(row);
                state.setText("Select a radio to connect.");
            });
        }

        @Override public void onScanFailed(int error) {
            handler.post(() -> {
                if (!scanning) return;
                stopScan();
                state.setText("Bluetooth scan failed (" + error + ").");
            });
        }
    };

    private void stopScan() {
        handler.removeCallbacks(scanTimeout);
        if (scanning && scanner != null) scanner.stopScan(discovery);
        scanning = false;
        scanButton.setEnabled(!profile.getString("gid", "").isEmpty());
    }

    private void connect(BluetoothDevice device) {
        stopScan();
        closeConnection();
        retryDevice = device;
        retries = 0;
        connectAttempt(device);
    }

    private void connectAttempt(BluetoothDevice device) {
        stage = "Bluetooth connection";
        state.setText("Connecting to radio…");
        connection = device.connectGatt(this, false, gatt, BluetoothDevice.TRANSPORT_LE);
        updateConnectionStatus();
        if (connection == null) {
            fail("Could not start the Bluetooth connection.");
            return;
        }
        handler.postDelayed(connectionTimeout, 30000);
    }

    private final Runnable connectionTimeout = () -> fail(stage + " timed out.");

    private void registerLocalGid(BluetoothGatt client) {
        long gid = Long.parseLong(profile.getString("gid", ""));
        stage = "Local GID registration";
        queueFrame(client, V1Protocol.frame(V1Protocol.SET_GID, PROFILE_SEQUENCE,
                V1Protocol.identity(gid, 0x3fff)));
    }

    private boolean subscribeInboxStatus(BluetoothGatt client) {
        BluetoothGattService service = client.getService(SERVICE);
        BluetoothGattCharacteristic status = service == null ? null : service.getCharacteristic(STATUS);
        BluetoothGattDescriptor descriptor = status == null ? null : status.getDescriptor(CCCD);
        if (descriptor == null || !client.setCharacteristicNotification(status, true)) return false;
        descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        return client.writeDescriptor(descriptor);
    }

    private final BluetoothGattCallback gatt = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt client, int status, int next) {
            handler.post(() -> {
                if (connection != client) return;
                if (status != BluetoothGatt.GATT_SUCCESS || next == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("Radio disconnected (" + status + ").");
                } else if (next == BluetoothProfile.STATE_CONNECTED) {
                    stage = "Radio service discovery";
                    if (!client.discoverServices()) fail("Could not query the radio's Bluetooth services.");
                }
            });
        }

        @Override public void onServicesDiscovered(BluetoothGatt client, int status) {
            handler.post(() -> {
                if (connection != client) return;
                BluetoothGattService service = client.getService(SERVICE);
                if (status != BluetoothGatt.GATT_SUCCESS || service == null
                        || service.getCharacteristic(STATUS) == null
                        || service.getCharacteristic(TX) == null
                        || service.getCharacteristic(RX) == null) {
                    fail("The v1 Bluetooth service did not expose the expected characteristics.");
                    return;
                }
                radioTx = service.getCharacteristic(TX);
                BluetoothGattCharacteristic radioRx = service.getCharacteristic(RX);
                BluetoothGattDescriptor subscription = radioRx.getDescriptor(CCCD);
                if (subscription == null || !client.setCharacteristicNotification(radioRx, true)) {
                    fail("The radio could not enable replies.");
                    return;
                }
                stage = "Radio reply subscription";
                subscription.setValue((radioRx.getProperties() & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                        ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                state.setText("Connected • Registering your local GID…");
                if (!client.writeDescriptor(subscription)) fail("Could not subscribe to radio replies.");
            });
        }

        @Override public void onDescriptorWrite(BluetoothGatt client, BluetoothGattDescriptor descriptor, int status) {
            handler.post(() -> {
                if (connection != client) return;
                UUID characteristic = descriptor.getCharacteristic().getUuid();
                if (characteristic.equals(STATUS)) {
                    statusSubscribed = status == BluetoothGatt.GATT_SUCCESS;
                    registerLocalGid(client);
                } else if (characteristic.equals(RX)) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        fail("Radio rejected the reply subscription (" + status + ").");
                    } else if (!subscribeInboxStatus(client)) {
                        registerLocalGid(client);
                    }
                }
            });
        }

        @Override public void onCharacteristicWrite(BluetoothGatt client, BluetoothGattCharacteristic characteristic, int status) {
            handler.post(() -> {
                if (connection != client || !characteristic.getUuid().equals(TX)) return;
                handler.removeCallbacks(writeCallbackTimeout);
                frameWriteInProgress = false;
                if (status != BluetoothGatt.GATT_SUCCESS) fail("Radio write failed (" + status + ").");
                else writeNext(client);
            });
        }

        @Override public void onCharacteristicChanged(BluetoothGatt client, BluetoothGattCharacteristic characteristic) {
            byte[] value = characteristic.getValue();
            if (value != null) onCharacteristicChanged(client, characteristic, value.clone());
        }

        @Override public void onCharacteristicRead(BluetoothGatt client, BluetoothGattCharacteristic characteristic,
                                                    int status) {
            byte[] value = characteristic.getValue();
            if (value != null) onCharacteristicRead(client, characteristic, value.clone(), status);
        }

        @Override public void onCharacteristicRead(BluetoothGatt client, BluetoothGattCharacteristic characteristic,
                                                    byte[] value, int status) {
            handler.post(() -> {
                if (connection != client || !FIRMWARE_REVISION.equals(characteristic.getUuid())) return;
                if (status == BluetoothGatt.GATT_SUCCESS && value.length != 0 && firmwareLabel != null) {
                    firmwareLabel.setText("Firmware " + new String(value, java.nio.charset.StandardCharsets.UTF_8).trim());
                }
                handler.removeCallbacks(firmwareReadTimeout);
                firmwareReadInProgress = false;
                writeNext(client);
            });
        }

        @Override public void onCharacteristicChanged(BluetoothGatt client, BluetoothGattCharacteristic characteristic, byte[] value) {
            handler.post(() -> {
                if (connection != client) return;
                if (characteristic.getUuid().equals(STATUS)) {
                    if (value.length > 0 && (value[0] & 1) != 0) {
                        inboxSignaled = true;
                        if (registered && pendingSend == 0 && inboxSequence == 0) scheduleInbox();
                    }
                    return;
                }
                if (!characteristic.getUuid().equals(RX)) return;
                protocol.accept(value, packet -> {
                    if (inboxSequence != 0 && (packet[1] & 255) == inboxSequence) {
                        handleInbox(packet);
                        return;
                    }
                    if (pendingSend != 0 && (packet[1] & 255) == pendingSend) {
                        int reply = packet[0] & 255;
                        if (groupOpcode != 0) {
                            boolean joined = groupOpcode == V1Protocol.SET_GID;
                            boolean ok = reply == (groupOpcode | 0x40);
                            if (ok) {
                                SharedPreferences.Editor edit = getSharedPreferences("groups", MODE_PRIVATE).edit();
                                if (joined) edit.putBoolean(groupAddress, true);
                                else edit.remove(groupAddress);
                                edit.apply();
                            }
                            Set<String> members = pendingGroupMembers;
                            pendingGroupMembers = null;
                            groupOpcode = 0;
                            pendingSend = 0;
                            handler.removeCallbacks(sendTimeout);
                            state.setText(ok ? (joined ? "Radio joined group." : "Radio left group.")
                                    : "Radio rejected group change.");
                            if (ok && joined && members != null) {
                                groupRosters().edit().putStringSet(groupAddress, members).apply();
                                queueGroupInvites(groupAddress, members);
                            }
                            scheduleInbox();
                            return;
                        }
                        if (reply == 0x43 || reply == 0xc3) {
                            int reason = V1Protocol.sendRejectionReason(packet);
                            if (reason == 32 && pendingMessagePayload != null
                                    && (!pendingPeriodicLocation || repeating) && busySendRetries++ < 2) {
                                handler.removeCallbacks(sendTimeout);
                                pendingSend = nextSequence();
                                state.setText("Radio channel busy. Retrying.");
                                waitingBusyRetry = true;
                                handler.postDelayed(retryBusySend, 1200L * busySendRetries);
                                return;
                            }
                            boolean accepted = reply == 0x43 && reason != 32;
                            String result = accepted ? "Radio accepted" : V1Protocol.rejectionStatus(reason);
                            if (!accepted) android.util.Log.w("GoTen", result + ", reason=" + reason);
                            pendingSend = 0;
                            pendingMessagePayload = null;
                            pendingPeriodicLocation = false;
                            if (photoPartSending) {
                                photoPartSending = false;
                                if (accepted) {
                                    int sent = photoPartCount - photoParts.size();
                                    if (photoParts.isEmpty()) {
                                        finishPhoto("Awaiting " + attachmentName() + " confirmation");
                                    } else {
                                        org.json.JSONArray row = outgoingRow(photoHistoryId);
                                        if (row != null) setOutgoingStatus(photoHistoryId, row,
                                                "Sending " + attachmentName() + " · " + sent + "/" + photoPartCount);
                                        handler.postDelayed(sendPhotoPart, 1200);
                                    }
                                } else finishPhoto("Transfer stopped: " + result);
                            } else {
                                updateOutgoing(result);
                            }
                            handler.removeCallbacks(sendTimeout);
                            state.setText(result);
                            scheduleInbox();
                        }
                        return;
                    }
                    if (packet[1] != PROFILE_SEQUENCE) return;
                    if (packet[0] == (V1Protocol.SET_GID | 0x40)) {
                        handler.removeCallbacks(connectionTimeout);
                        registered = true;
                        retries = 0;
                        updateConnectionStatus();
                        firmwareReadPending = true;
                        writeNext(client);
                        scheduleInbox();
                        state.setText("Connected • Local GID registered.");
                    } else if (packet[0] == (byte) (V1Protocol.SET_GID | 0xc0)) {
                        fail("The radio rejected GoTen’s local GID.");
                    }
                });
            });
        }
    };

    private void queueFrame(BluetoothGatt client, byte[] frame) {
        for (int offset = 0; offset < frame.length; offset += 20) {
            outgoing.add(Arrays.copyOfRange(frame, offset, Math.min(frame.length, offset + 20)));
        }
        writeNext(client);
    }

    private void writeNext(BluetoothGatt client) {
        if (connection != client || frameWriteInProgress || firmwareReadInProgress) return;
        byte[] chunk = outgoing.peek();
        if (chunk == null) {
            if (firmwareReadPending) {
                firmwareReadPending = false;
                BluetoothGattService info = client.getService(DEVICE_INFORMATION);
                BluetoothGattCharacteristic revision = info == null ? null : info.getCharacteristic(FIRMWARE_REVISION);
                if (revision != null && client.readCharacteristic(revision)) {
                    firmwareReadInProgress = true;
                    handler.postDelayed(firmwareReadTimeout, 2000);
                }
            }
            return;
        }
        radioTx.setValue(chunk);
        if (client.writeCharacteristic(radioTx)) {
            outgoing.remove();
            frameWriteInProgress = true;
            handler.postDelayed(writeCallbackTimeout, 5000);
            writeStartRetries = 0;
        } else if (++writeStartRetries <= 5) {
            handler.removeCallbacks(retryWriteStart);
            handler.postDelayed(retryWriteStart, 120);
        } else {
            fail("Could not write to the radio.");
        }
    }

    private void fail(String message) {
        BluetoothDevice device = retryDevice;
        boolean willRetry = alwaysConnected() && device != null && retries < 3 && adapter.isEnabled();
        closeConnection(willRetry);
        if (willRetry) {
            retryDevice = device;
            retries++;
            state.setText(message + " Retrying (" + retries + "/3).");
            handler.postDelayed(reconnect, 1500L * retries);
        } else state.setText(message + " Scan to try again.");
    }

    private void closeConnection() {
        closeConnection(false);
    }

    private void closeConnection(boolean keepMonitor) {
        handler.removeCallbacks(reconnect);
        retryDevice = null;
        if (!keepMonitor) {
            stopService(new Intent(this, RadioMonitor.class));
            monitorStarted = false;
        }
        stopRepeating();
        if (firmwareLabel != null) firmwareLabel.setText("Firmware version unavailable");
        updateOutgoing("Unconfirmed");
        finishPhoto("Transfer stopped: radio disconnected");
        incomingPhotos.clear();
        receiptsToSend.clear();
        if (!keepMonitor) groupInvites.clear();
        pendingGroupMembers = null;
        handler.removeCallbacks(connectionTimeout);
        handler.removeCallbacks(sendTimeout);
        handler.removeCallbacks(pollInbox);
        handler.removeCallbacks(inboxTimeout);
        inboxSequence = 0;
        groupOpcode = 0;
        pendingSend = 0;
        registered = false;
        radioCharge = -1;
        nextBatteryRead = 0;
        outgoing.clear();
        frameWriteInProgress = false;
        firmwareReadInProgress = false;
        firmwareReadPending = false;
        writeStartRetries = 0;
        handler.removeCallbacks(retryWriteStart);
        handler.removeCallbacks(firmwareReadTimeout);
        handler.removeCallbacks(retryBusySend);
        handler.removeCallbacks(writeCallbackTimeout);
        waitingBusyRetry = false;
        pendingPeriodicLocation = false;
        pendingMessagePayload = null;
        busySendRetries = 0;
        statusSubscribed = false;
        inboxSignaled = false;
        protocol.reset();
        radioTx = null;
        BluetoothGatt previous = connection;
        connection = null;
        if (previous != null) previous.close();
        updateConnectionStatus();
    }

    private void updateConnectionStatus() {
        if (connectionHeader == null) return;
        String status = registered ? "goTenna connected"
                : connection == null ? "goTenna disconnected" : "Connecting to goTenna…";
        String headerStatus = registered ? "v1 connected"
                : connection == null ? "Disconnected" : "Connecting";
        connectionHeader.setText(registered && radioCharge >= 0
                ? headerStatus + " · " + radioCharge + "%" : headerStatus);
        connectionHeader.setTextColor(registered ? 0xff75deaa : MUTED);
        if (alwaysConnected() && connection != null && inForeground && !monitorStarted) {
            Intent monitor = new Intent(this, RadioMonitor.class).putExtra(RadioMonitor.STATUS, status);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(monitor);
            else startService(monitor);
            monitorStarted = true;
        } else if (monitorStarted) {
            getSystemService(android.app.NotificationManager.class).notify(
                    RadioMonitor.FOREGROUND_ID, RadioMonitor.statusNotification(this, status));
        }
        if (!monitorStarted && (Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)) {
            getSystemService(android.app.NotificationManager.class).notify(
                    RadioMonitor.STATUS_ID, RadioMonitor.statusNotification(this, status));
        }
    }

    private boolean alwaysConnected() {
        return getPreferences(MODE_PRIVATE).getBoolean("always_connected", true);
    }

    private void showHelp() {
        String[] topics = {"Radio setup", "Messaging and delivery", "Maps and location", "Privacy", "About GoTen",
                "v1 and Mesh compatibility", "Power, charging and lights", "Range and placement",
                "Encryption", "Group size and receipts", "Firmware and radio care",
                "Send feedback"};
        String[] answers = {
                "Extend your original v1 antenna and scan from Radio. If it drops out, check Nearby devices access, battery restrictions, and the status shown in Radio.",
                "Start a direct message using a GID, join a group with its group GID, or send a public Shout. Radio accepted means your radio accepted the send. Recipient confirmed means a compatible GoTen app returned a receipt.",
                "The overview is included. Download detailed state maps before leaving coverage. Use My location to get coordinates, share them by radio, or save a pin.",
                "GoTen uses a local profile. Contacts, messages, keys and maps are stored on this phone. State downloads contact the public map mirror. A Shout or nearby ping is public to compatible radios in range.",
                "GoTen is a free, open-source Android companion for the original goTenna v1.",
                "GoTen supports the original goTenna v1. The goTenna Mesh uses a different radio band and cannot exchange messages with v1.",
                "Extend the v1 antenna to turn it on and retract it to turn it off. Charge through micro-USB until the red charging light goes out. The original guide quoted 20+ hours on standby. Actual runtime and charging time vary with battery condition and radio use. Check Radio for the Bluetooth connection state and estimated charge.",
                "Keep the antenna extended and the radio upright and clear of metal. Buildings and terrain reduce range. If delivery is unconfirmed, move to a clearer location and check that both phones are connected to their radios.",
                "GoTen encrypts outgoing direct and group chat messages and can receive unencrypted messages from compatible older apps. Nearby Ping, Shout, and Emergency are public.",
                "Radio groups use a shared group GID. New groups can have up to six people, including the organizer. Check Outgoing History to see who confirmed. Radio accepted means the local radio accepted the send.",
                "Radio shows the firmware version when available. Firmware access is read-only. Keep the USB port dry and avoid submerging the radio."
        };
        new android.app.AlertDialog.Builder(this).setTitle("GoTen help")
                .setItems(topics, (dialog, which) -> {
                    if (which == answers.length) {
                        EditText feedback = new EditText(this);
                        feedback.setHint("Describe what happened");
                        new android.app.AlertDialog.Builder(this).setTitle("Feedback")
                                .setView(feedback).setPositiveButton("Share draft", (prompt, button) -> {
                                    Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                                            .putExtra(Intent.EXTRA_SUBJECT, "GoTen feedback")
                                            .putExtra(Intent.EXTRA_TEXT, feedback.getText().toString());
                                    startActivity(Intent.createChooser(share, "Share GoTen feedback"));
                                }).setNegativeButton("Cancel", null).show();
                    } else new android.app.AlertDialog.Builder(this).setTitle(topics[which])
                            .setMessage(answers[which]).setPositiveButton("Close", null).show();
                })
                .setNegativeButton("Close", null).show();
    }

    @Override protected void onDestroy() {
        stopTrip();
        stopScan();
        closeConnection();
        super.onDestroy();
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout layout = column();
        GradientDrawable background = new GradientDrawable();
        background.setColor(PANEL);
        background.setCornerRadius(dp(18));
        layout.setBackground(background);
        layout.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(18);
        parent.addView(layout, params);
        return layout;
    }

    private TextView sectionLabel(String text, String mark) {
        TextView heading = label(text, 21, WHITE);
        markLabel(heading, mark, 32);
        return heading;
    }

    private void markLabel(TextView heading, String mark, int size) {
        int resource = getResources().getIdentifier(mark, "drawable", getPackageName());
        android.graphics.drawable.Drawable icon = getDrawable(resource);
        icon.setBounds(0, 0, dp(size), dp(size));
        heading.setCompoundDrawablePadding(dp(8));
        heading.setCompoundDrawablesRelative(icon, null, null, null);
        heading.setGravity(android.view.Gravity.CENTER_VERTICAL);
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setPadding(0, dp(4), 0, dp(4));
        return label;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private void styleButton(Button button, boolean primary) {
        button.setTextColor(primary ? NAVY : WHITE);
        android.graphics.drawable.StateListDrawable backgrounds = new android.graphics.drawable.StateListDrawable();
        backgrounds.addState(new int[]{-android.R.attr.state_enabled}, rounded(primary ? MUTED : PANEL, 14));
        backgrounds.addState(new int[]{}, rounded(primary ? ORANGE : 0xff2b3a50, 14));
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x44ffffff), backgrounds, null));
    }

    private Button button(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-1, -2);
        spacing.topMargin = dp(6);
        button.setLayoutParams(spacing);
        styleButton(button, true);
        return button;
    }
}
