package ru.electroshop.monitoring.collector.service;

import org.eclipse.milo.opcua.sdk.client.OpcUaClient;
import org.eclipse.milo.opcua.sdk.client.SessionActivityListener;
import org.eclipse.milo.opcua.sdk.client.api.UaSession;
import org.eclipse.milo.opcua.sdk.client.api.identity.AnonymousProvider;
import org.eclipse.milo.opcua.sdk.client.api.subscriptions.UaMonitoredItem;
import org.eclipse.milo.opcua.sdk.client.api.subscriptions.UaSubscription;
import org.eclipse.milo.opcua.sdk.client.api.subscriptions.UaSubscriptionManager;
import org.eclipse.milo.opcua.stack.core.AttributeId;
import org.eclipse.milo.opcua.stack.core.Identifiers;
import org.eclipse.milo.opcua.stack.core.StatusCodes;
import org.eclipse.milo.opcua.stack.core.security.SecurityPolicy;
import org.eclipse.milo.opcua.stack.core.types.builtin.DataValue;
import org.eclipse.milo.opcua.stack.core.types.builtin.DateTime;
import org.eclipse.milo.opcua.stack.core.types.builtin.ExtensionObject;
import org.eclipse.milo.opcua.stack.core.types.builtin.LocalizedText;
import org.eclipse.milo.opcua.stack.core.types.builtin.NodeId;
import org.eclipse.milo.opcua.stack.core.types.builtin.QualifiedName;
import org.eclipse.milo.opcua.stack.core.types.builtin.StatusCode;
import org.eclipse.milo.opcua.stack.core.types.enumerated.DataChangeTrigger;
import org.eclipse.milo.opcua.stack.core.types.enumerated.DeadbandType;
import org.eclipse.milo.opcua.stack.core.types.enumerated.MonitoringMode;
import org.eclipse.milo.opcua.stack.core.types.enumerated.NodeClass;
import org.eclipse.milo.opcua.stack.core.types.enumerated.TimestampsToReturn;
import org.eclipse.milo.opcua.stack.core.types.structured.DataChangeFilter;
import org.eclipse.milo.opcua.stack.core.types.structured.EndpointDescription;
import org.eclipse.milo.opcua.stack.core.types.structured.MonitoredItemCreateRequest;
import org.eclipse.milo.opcua.stack.core.types.structured.MonitoringParameters;
import org.eclipse.milo.opcua.stack.core.types.structured.ReadValueId;
import org.eclipse.milo.opcua.stack.core.types.structured.ReferenceDescription;
import org.eclipse.milo.opcua.stack.core.util.EndpointUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.electroshop.monitoring.collector.config.CollectorProperties;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.eclipse.milo.opcua.stack.core.types.builtin.unsigned.Unsigned.uint;

/**
 * One OPC UA connection (row of asutp_connection): Milo client, security None, anonymous; one subscription with a
 * monitored item per channel (DataChangeTrigger.StatusValueTimestamp, so frozen values with a new source timestamp
 * still arrive). Variables found under the server's own namespaces that have no channel are also monitored and
 * counted as unknown signals. Connects in a retry loop (the server may start later or restart); a session that stays
 * inactive longer than collector.opcua.reset-after-inactive-s, or a failed subscription transfer, recreates the
 * client / subscription.
 */
public class OpcUaConnection {
    private static final Logger log = LoggerFactory.getLogger(OpcUaConnection.class);

    private final int id;
    private final String name;
    private final String address;
    private final CollectorProperties.Opcua cfg;
    private final SignalProcessor signals;
    private final CommSessionService sessions;
    private final SupervisionService supervision;
    private final Map<NodeId, ChannelInfo> channelsByNode = new LinkedHashMap<>();
    private final ScheduledExecutorService executor;

    private volatile OpcUaClient client;
    private volatile boolean running;
    private volatile boolean sessionActive;
    private volatile Instant inactiveSince;
    private volatile Instant connectedSince;
    private boolean firstAttempt = true;
    private int failedAttempts;

    public OpcUaConnection(int id, String name, String address, List<ChannelInfo> channels,
                           CollectorProperties.Opcua cfg, SignalProcessor signals, CommSessionService sessions,
                           SupervisionService supervision) {
        this.id = id;
        this.name = name;
        this.address = address;
        this.cfg = cfg;
        this.signals = signals;
        this.sessions = sessions;
        this.supervision = supervision;
        for (ChannelInfo c : channels) {
            try {
                channelsByNode.put(NodeId.parse(c.signalAddress()), c);
            } catch (Exception e) {
                log.error("Channel {}: invalid signal address '{}': {}", c.id(), c.signalAddress(), e.getMessage());
            }
        }
        AtomicInteger n = new AtomicInteger();
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "opcua-conn-" + id + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    public int id() { return id; }
    public String address() { return address; }
    public boolean isConnected() { return client != null && sessionActive; }
    public Instant connectedSince() { return connectedSince; }

    public void start() {
        running = true;
        log.info("Connection {} '{}': OPC UA endpoint {}, {} channels", id, name, address, channelsByNode.size());
        executor.execute(this::attempt);
        executor.scheduleWithFixedDelay(this::watchdog, 5, 5, TimeUnit.SECONDS);
    }

    public void stop() {
        running = false;
        executor.shutdownNow();
        disconnectQuietly();
        sessions.onDisconnected(id);
    }

    private void attempt() {
        if (!running || client != null) {
            return;
        }
        try {
            connect();
            failedAttempts = 0;
        } catch (Exception e) {
            failedAttempts++;
            disconnectQuietly();
            if (failedAttempts == 1 || failedAttempts % 20 == 0) {
                log.warn("Connection {}: OPC UA server {} not available (attempt {}): {}", id, address,
                        failedAttempts, rootMessage(e));
            }
        } finally {
            if (firstAttempt) {
                firstAttempt = false;
                supervision.firstAttemptFinished(id);
            }
        }
        if (client == null && running) {
            executor.schedule(this::attempt, cfg.reconnectDelayMs(), TimeUnit.MILLISECONDS);
        }
    }

    private void connect() throws Exception {
        URI uri = URI.create(address);
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 4840;
        OpcUaClient c = OpcUaClient.create(address,
                endpoints -> selectEndpoint(endpoints, host, port),
                b -> b.setApplicationName(LocalizedText.english("collector-service"))
                        .setApplicationUri("urn:electroshop:collector-service")
                        .setIdentityProvider(new AnonymousProvider())
                        .setRequestTimeout(uint(cfg.requestTimeoutMs()))
                        .build());
        c.addSessionActivityListener(new SessionActivityListener() {
            @Override
            public void onSessionActive(UaSession session) {
                sessionActive = true;
                inactiveSince = null;
                connectedSince = Instant.now();
                sessions.onConnected(id);
            }

            @Override
            public void onSessionInactive(UaSession session) {
                sessionActive = false;
                inactiveSince = Instant.now();
                connectedSince = null;
                sessions.onDisconnected(id);
                log.warn("Connection {}: OPC UA session inactive", id);
            }
        });
        c.getSubscriptionManager().addSubscriptionListener(new UaSubscriptionManager.SubscriptionListener() {
            @Override
            public void onSubscriptionTransferFailed(UaSubscription subscription, StatusCode statusCode) {
                log.warn("Connection {}: subscription transfer failed ({}), recreating", id, statusCode);
                executor.execute(() -> {
                    try {
                        subscribe(c);
                    } catch (Exception e) {
                        log.warn("Connection {}: subscription not recreated: {}", id, rootMessage(e));
                        reset();
                    }
                });
            }
        });
        client = c;
        c.connect().get(cfg.requestTimeoutMs() * 2, TimeUnit.MILLISECONDS);
        subscribe(c);
        log.info("Connection {}: connected to {}", id, address);
    }

    private Optional<EndpointDescription> selectEndpoint(List<EndpointDescription> endpoints, String host, int port) {
        return endpoints.stream()
                .filter(e -> SecurityPolicy.None.getUri().equals(e.getSecurityPolicyUri()))
                .findFirst()
                .map(e -> EndpointUtil.updateUrl(e, host, port));
    }

    /** Creates the subscription with a monitored item per channel and per unknown variable. */
    private void subscribe(OpcUaClient c) throws Exception {
        List<NodeId> nodes = new ArrayList<>(channelsByNode.keySet());
        List<NodeId> unknown = findUnknownVariables(c);
        nodes.addAll(unknown);
        UaSubscription sub = c.getSubscriptionManager().createSubscription(cfg.publishingMs())
                .get(cfg.requestTimeoutMs(), TimeUnit.MILLISECONDS);
        DataChangeFilter filter = new DataChangeFilter(DataChangeTrigger.StatusValueTimestamp,
                uint(DeadbandType.None.getValue()), 0.0);
        ExtensionObject filterObj = ExtensionObject.encode(c.getStaticSerializationContext(), filter);
        List<MonitoredItemCreateRequest> requests = new ArrayList<>();
        for (NodeId node : nodes) {
            ReadValueId rv = new ReadValueId(node, AttributeId.Value.uid(), null, QualifiedName.NULL_VALUE);
            MonitoringParameters mp = new MonitoringParameters(sub.nextClientHandle(), cfg.publishingMs(), filterObj,
                    uint(10), true);
            requests.add(new MonitoredItemCreateRequest(rv, MonitoringMode.Reporting, mp));
        }
        List<UaMonitoredItem> items = sub.createMonitoredItems(TimestampsToReturn.Both, requests,
                (item, i) -> {
                    NodeId node = nodes.get(i);
                    ChannelInfo ch = channelsByNode.get(node);
                    if (ch != null) {
                        item.setValueConsumer(dv -> onValue(ch, dv));
                    } else {
                        String signal = node.toParseableString();
                        item.setValueConsumer(dv -> signals.onUnknown(id, signal));
                    }
                }).get(cfg.requestTimeoutMs(), TimeUnit.MILLISECONDS);
        int ok = 0;
        for (int i = 0; i < items.size(); i++) {
            UaMonitoredItem item = items.get(i);
            if (item.getStatusCode().isGood()) {
                ok++;
            } else {
                ChannelInfo ch = channelsByNode.get(nodes.get(i));
                log.warn("Connection {}: signal {} (channel {}) not monitored: {}", id, nodes.get(i).toParseableString(),
                        ch != null ? ch.id() : "-", statusName(item.getStatusCode()));
            }
        }
        log.info("Connection {}: subscription {} with {} of {} monitored items ({} unknown signals)", id,
                sub.getSubscriptionId(), ok, items.size(), unknown.size());
    }

    /** Variables of non-standard namespaces under Objects that have no channel (depth-limited browse). */
    private List<NodeId> findUnknownVariables(OpcUaClient c) {
        List<NodeId> result = new ArrayList<>();
        try {
            Set<NodeId> visited = new HashSet<>();
            browse(c, Identifiers.ObjectsFolder, 0, visited, result);
        } catch (Exception e) {
            log.debug("Connection {}: browse failed: {}", id, e.toString());
        }
        return result;
    }

    private void browse(OpcUaClient c, NodeId node, int depth, Set<NodeId> visited, List<NodeId> out) throws Exception {
        if (depth > 5 || visited.size() > 2000 || !visited.add(node)) {
            return;
        }
        for (ReferenceDescription rd : c.getAddressSpace().browse(node)) {
            Optional<NodeId> child = rd.getNodeId().toNodeId(c.getNamespaceTable());
            if (child.isEmpty() || child.get().getNamespaceIndex().intValue() == 0) {
                continue;
            }
            if (rd.getNodeClass() == NodeClass.Variable) {
                if (!channelsByNode.containsKey(child.get())) {
                    out.add(child.get());
                }
            } else if (rd.getNodeClass() == NodeClass.Object) {
                browse(c, child.get(), depth + 1, visited, out);
            }
        }
    }

    private void onValue(ChannelInfo ch, DataValue dv) {
        try {
            Object value = dv.getValue() != null ? dv.getValue().getValue() : null;
            signals.onValue(ch, value, statusName(dv.getStatusCode()), timestamp(dv));
        } catch (Exception e) {
            log.warn("Channel {}: value not processed: {}", ch.id(), e.toString());
        }
    }

    static String statusName(StatusCode sc) {
        if (sc == null || sc.isGood()) {
            return SignalProcessor.GOOD;
        }
        return StatusCodes.lookup(sc.getValue()).map(a -> a[0])
                .orElse(String.format("0x%08X", sc.getValue()));
    }

    static Instant timestamp(DataValue dv) {
        DateTime t = dv.getSourceTime();
        if (t == null || t.isNull()) {
            t = dv.getServerTime();
        }
        return t == null || t.isNull() ? Instant.now() : t.getJavaInstant();
    }

    private void watchdog() {
        Instant since = inactiveSince;
        if (running && client != null && !sessionActive && since != null
                && since.plusSeconds(cfg.resetAfterInactiveS()).isBefore(Instant.now())) {
            log.warn("Connection {}: session inactive since {}, recreating the client", id, since);
            reset();
        }
    }

    private void reset() {
        disconnectQuietly();
        sessions.onDisconnected(id);
        if (running) {
            executor.schedule(this::attempt, cfg.reconnectDelayMs(), TimeUnit.MILLISECONDS);
        }
    }

    private void disconnectQuietly() {
        OpcUaClient c = client;
        client = null;
        sessionActive = false;
        inactiveSince = null;
        connectedSince = null;
        if (c != null) {
            try {
                c.disconnect().get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // the server is probably gone
            }
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}
