import javax.swing.*;
import javax.swing.table.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.awt.Component;
import java.awt.Color;

import oshi.SystemInfo;
import oshi.hardware.*;
import oshi.software.os.OperatingSystem;

public class Node {
    private static final int UPDATE_INTERVAL = 5000;
    private static final int SERVER_PORT = 12345; 
    private static final int BROADCAST_PORT = 54321;
    static Map<String, ClientHandler> connectedClients = new ConcurrentHashMap<>();
    private static DefaultTableModel model;
    private static JTable table;
    private static Map<String, Benchmark> benchmarks = new HashMap<>();
    private static boolean isServer = false;
    private static String nodeId;
    private static ServerSocket serverSocket;
    private static Socket serverConnection;
    private static ObjectOutputStream oosToServer;
    private static volatile boolean connectedToServer = false; // Nueva variable
    private static String serverIp;
    private static JFrame frame;
    private static String nextServerIp = null;
    private static boolean isNextServer = false;
    private static String nextServerId = null;

    // Variables para tolerancia a fallos
    private static String backupServerIp = null;
    private static boolean isBackupServer = false;
    private static String backupServerId = null;

    // Agregamos una referencia al hilo que maneja la conexión al servidor
    private static Thread serverListenerThread;

    public static void main(String[] args) {
        nodeId = loadNodeId();
        if (nodeId == null) {
            nodeId = JOptionPane.showInputDialog("Ingresa tu nombre o identificador:");
            saveNodeId(nodeId);
        }

        serverIp = listenForBroadcast();

        if (serverIp != null) {
            isServer = false;
            connectToServer(serverIp);
        } else {
            isServer = true;
            initializeGUI();
            startServer();
        }

        // Iniciar monitoreo del sistema
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        scheduler.scheduleAtFixedRate(() -> {
            if (isServer) {
                updateServerData();
                checkForRoleSwitch();
            } else {
                sendSpecsToServer();
            }
        }, 1000, UPDATE_INTERVAL, TimeUnit.MILLISECONDS); 
    }

    private static String listenForBroadcast() {
        String serverIp = null;
        try {
            DatagramSocket socket = new DatagramSocket(BROADCAST_PORT);
            socket.setSoTimeout(5000); // Esperar hasta 5 segundos
            byte[] buffer = new byte[256];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            socket.receive(packet);
            String received = new String(packet.getData(), 0, packet.getLength());
            if (received.startsWith("SERVER_BROADCAST")) {
                serverIp = received.substring("SERVER_BROADCAST".length()).trim();
                System.out.println("Servidor encontrado en: " + serverIp);
            }
            socket.close();
        } catch (SocketTimeoutException e) {
            System.out.println("No se encontró servidor existente. Este nodo se convertirá en servidor.");
        } catch (IOException e) {
            e.printStackTrace();
        }
        return serverIp;
    }

    private static void sendBroadcast() {
        try {
            DatagramSocket socket = new DatagramSocket();
            socket.setBroadcast(true);
            String message = "SERVER_BROADCAST " + InetAddress.getLocalHost().getHostAddress();
            byte[] buffer = message.getBytes();
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length, getBroadcastAddress(), BROADCAST_PORT);
            socket.send(packet);
            socket.close();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private static InetAddress getBroadcastAddress() throws IOException {
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces.hasMoreElements()){
            NetworkInterface networkInterface = interfaces.nextElement();
            if (networkInterface.isLoopback() || !networkInterface.isUp()){
                continue;
            }
            for (InterfaceAddress interfaceAddress : networkInterface.getInterfaceAddresses()){
                InetAddress broadcast = interfaceAddress.getBroadcast();
                if (broadcast != null){
                    return broadcast;
                }
            }
        }
        return InetAddress.getByName("255.255.255.255");
    }

    private static void initializeGUI() {
        // Inicializar componentes GUI
        String[] columnNames = {
                "ID", "Cliente/Servidor", "Modelo Procesador", "Velocidad (GHz)",
                "Nucleos", "Disco Duro Total (GB)", "SO", "CPU Libre (%)",
                "Memoria Libre (MB)", "Ancho Banda Libre (%)", "Disco Libre (GB)", "Estado", "Puntuacion"
        };

        model = new DefaultTableModel(columnNames, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };

        table = new JTable(model);

        // Configurar frame
        frame = new JFrame("Monitor de Sistemas");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.add(new JScrollPane(table));
        frame.setSize(1200, 400);
        frame.setVisible(true);

        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value,
                    boolean isSelected, boolean hasFocus, int row, int column) {
                Component cell = super.getTableCellRendererComponent(
                        table, value, isSelected, hasFocus, row, column);

                if ("Servidor".equals(model.getValueAt(row, 1))) {
                    cell.setBackground(Color.WHITE);
                    cell.setForeground(Color.BLACK);
                } else if ("DESCONECTADO".equals(model.getValueAt(row, 11))) {
                    cell.setBackground(Color.WHITE);
                    cell.setForeground(Color.BLACK);
                } else {
                    cell.setBackground(Color.WHITE);
                    cell.setForeground(Color.BLACK);
                }
                return cell;
            }
        });

        // Ordenar la tabla por puntuación de forma descendente
        TableRowSorter<TableModel> sorter = new TableRowSorter<>(model);
        table.setRowSorter(sorter);
        sorter.setComparator(12, Comparator.comparingInt(o -> Integer.parseInt(o.toString())));
        sorter.setSortKeys(Collections.singletonList(new RowSorter.SortKey(12, SortOrder.DESCENDING)));

        // Inicializar benchmarks
        initializeBenchmarks();
    }

    private static void initializeBenchmarks() {
        benchmarks.put("AMD Ryzen 5 PRO 4650G with Radeon Graphics", new Benchmark(488.4, 3937.5));
        benchmarks.put("AMD Ryzen 7 4700U with Radeon Graphics", new Benchmark(494.4, 3385.5));
        benchmarks.put("AMD Ryzen 3 3200G with Radeon Vega Graphics", new Benchmark(403.2, 1585.4));
        benchmarks.put("Intel(R) Core(TM) i5-6300HQ CPU @ 2.30GHz   2.30 GHz", new Benchmark(212.5, 770.6));
        benchmarks.put("AMD Ryzen 5 7520U with Radeon Graphics", new Benchmark(205.4, 1068.4));
        // Agregar más benchmarks si es necesario
    }

    private static void startServer() {
        try {
            serverSocket = new ServerSocket(SERVER_PORT);
            int port = serverSocket.getLocalPort();
            System.out.println("Servidor iniciado en el puerto: " + port);

            // Mover addServerData() aquí si es necesario
            if (!isServerDataAdded) {
                addServerData();
                isServerDataAdded = true;
            }

            // Iniciar envío de broadcast
            startBroadcasting();

            new Thread(() -> {
                while (isServer) {
                    try {
                        Socket clientSocket = serverSocket.accept();
                        ClientHandler handler = new ClientHandler(clientSocket);
                        new Thread(handler).start();
                    } catch (IOException e) {
                        if (isServer) { // Si aún es servidor, mostrar error
                            e.printStackTrace();
                        } else {
                            break; // Si ya no es servidor, salir del bucle
                        }
                    }
                }
            }).start();

        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private static ScheduledExecutorService broadcastScheduler;

    private static void startBroadcasting() {
        // Iniciar envío de broadcast
        broadcastScheduler = Executors.newScheduledThreadPool(1);
        broadcastScheduler.scheduleAtFixedRate(() -> {
            sendBroadcast();
        }, 0, 2, TimeUnit.SECONDS); // Enviar broadcast cada 2 segundos
    }

    private static void stopBroadcasting() {
        if (broadcastScheduler != null && !broadcastScheduler.isShutdown()) {
            broadcastScheduler.shutdownNow();
        }
    }

    private static boolean isServerDataAdded = false; // Variable para evitar duplicar datos del servidor

    private static void connectToServer(String ip) {
        try {
            serverConnection = new Socket(ip, SERVER_PORT); 
            oosToServer = new ObjectOutputStream(serverConnection.getOutputStream());
            isNextServer = false; // Reiniciar banderas
            isBackupServer = false;
            connectedToServer = true; // Actualizar estado de conexión

            sendSpecsToServer();

            // Interrumpir el hilo anterior si existe
            if (serverListenerThread != null && serverListenerThread.isAlive()) {
                serverListenerThread.interrupt();
            }

            serverListenerThread = new Thread(() -> {
                try {
                    ObjectInputStream ois = new ObjectInputStream(serverConnection.getInputStream());
                    while (connectedToServer) {
                        Object obj = ois.readObject();
                        if (obj instanceof Map) {
                            Map<String, Object> message = (Map<String, Object>) obj;
                            handleServerMessage(message);
                        }
                    }
                } catch (IOException | ClassNotFoundException e) {
                    if (connectedToServer) {
                        System.out.println("Conexión perdida con el servidor.");
                        handleServerFailure();
                    }
                }
            });
            serverListenerThread.start();

        } catch (IOException e) {
            e.printStackTrace();
            handleServerFailure();
        }
    }

    private static void handleServerFailure() {
        connectedToServer = false; // Actualizar estado de conexión

        // Cerrar la conexión si no está cerrada
        try {
            if (serverConnection != null && !serverConnection.isClosed()) {
                serverConnection.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        // Interrumpir el hilo que escucha del servidor
        if (serverListenerThread != null && serverListenerThread.isAlive()) {
            serverListenerThread.interrupt();
        }

        if (isBackupServer) {
            System.out.println("Este cliente es el servidor de respaldo designado. Convirtiéndose en servidor.");
            isServer = true;
            initializeGUI();
            isServerDataAdded = false; // Reiniciar bandera
            startServer();
        } else if (backupServerIp != null) {
            System.out.println("Intentando conectar al servidor de respaldo: " + backupServerIp);
            // Esperar un poco para que el nuevo servidor se levante
            try { Thread.sleep(5000); } catch (InterruptedException e) { }
            connectToServer(backupServerIp);
        } else {
            System.out.println("No se pudo determinar el servidor de respaldo. Escuchando broadcast.");
            serverIp = listenForBroadcast();
            if (serverIp != null) {
                connectToServer(serverIp);
            } else {
                isServer = true;
                initializeGUI();
                isServerDataAdded = false; // Reiniciar bandera
                startServer();
            }
        }
    }

    private static void handleServerMessage(Map<String, Object> message) {
        String command = (String) message.get("command");
        if ("BECOME_SERVER".equals(command)) {
            Map<String, Object> connectedClientsData = (Map<String, Object>) message.get("connectedClientsData");
            becomeServer(connectedClientsData);
        } else if ("NEW_SERVER".equals(command)) {
            // Reconectar al nuevo servidor
            String newServerIp = (String) message.get("serverIp");
            int newServerPort = (int) message.get("serverPort");
            reconnectToNewServer(newServerIp, newServerPort);
        } else if ("BACKUP_SERVER_INFO".equals(command)) {
            backupServerIp = (String) message.get("backupServerIp");
            backupServerId = (String) message.get("backupServerId");

            isBackupServer = backupServerIp.equals(getLocalIp());

            System.out.println("Información del servidor de respaldo recibida. IP: " + backupServerIp);
        }

    }

    private static String getLocalIp() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (UnknownHostException e) {
            e.printStackTrace();
        }
        return null;
    }

    private static void becomeServer(Map<String, Object> connectedClientsData) {
        try {
            connectedToServer = false; // Actualizar estado de conexión

            // Cerrar la conexión si no está cerrada
            if (serverConnection != null && !serverConnection.isClosed()) {
                serverConnection.close();
            }

            // Interrumpir el hilo que escucha del servidor
            if (serverListenerThread != null && serverListenerThread.isAlive()) {
                serverListenerThread.interrupt();
            }

            String currentNodeId = nodeId;
            connectedClients.remove(currentNodeId);

            isServer = true;
            isServerDataAdded = false; // Reiniciar bandera
            System.out.println("Este nodo ahora es un servidor.");

            SwingUtilities.invokeLater(() -> {
                initializeGUI();

                // Agregar los datos del servidor
                addServerData();
                isServerDataAdded = true;

                List<Object[]> tableData = (List<Object[]>) connectedClientsData.get("tableData");
                for (Object[] row : tableData) {
                    if (!row[0].equals(currentNodeId)) { 
                        model.addRow(row);
                    }
                }

                updateRoleTags(); 
            });

            startServer();

        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private static void sendSpecsToServer() {
        try {
            Map<String, Object> specs = getSystemSpecs();

            oosToServer.writeObject(specs);
            oosToServer.reset();
        } catch (IOException e) {
            System.out.println("Error al enviar especificaciones al servidor: " + e.getMessage());
            handleServerFailure(); // Manejar fallo al enviar datos
        }
    }

    private static Map<String, Object> getSystemSpecs() {
        SystemInfo si = new SystemInfo();
        HardwareAbstractionLayer hal = si.getHardware();
        CentralProcessor processor = hal.getProcessor();
        GlobalMemory memory = hal.getMemory();
        List<HWDiskStore> diskStores = hal.getDiskStores();
        List<NetworkIF> networks = hal.getNetworkIFs();
        OperatingSystem os = si.getOperatingSystem();

        // Calcular el porcentaje de CPU libre
        long[] prevTicks = processor.getSystemCpuLoadTicks();
        try { Thread.sleep(1000); } catch (InterruptedException e) { }
        double cpuFree = 100.0 - (processor.getSystemCpuLoadBetweenTicks(prevTicks) * 100);

        // Memoria libre en MB
        int freeMemory = (int) (memory.getAvailable() / (1024 * 1024));

        // Ancho de banda libre
        double bandwidthFree = 100.0;
        if (!networks.isEmpty()) {
            NetworkIF net = networks.get(0);
            net.updateAttributes();
            long totalBytes = net.getBytesRecv() + net.getBytesSent();
            bandwidthFree = 100.0 - (totalBytes % 100);
        }

        // Espacio libre en disco
        File rootDisk = new File("/");
        double diskFree = rootDisk.getUsableSpace() / (1024.0 * 1024 * 1024); // GB

        // Frecuencia promedio actual del procesador en GHz
        long[] frequencies = processor.getCurrentFreq();
        double averageFreq = Arrays.stream(frequencies).average().orElse(0) / 1e9;

        Map<String, Object> specs = new HashMap<>();
        specs.put("command", "UPDATE_SPECS");
        specs.put("ID", nodeId);
        specs.put("Modelo del Procesador", processor.getProcessorIdentifier().getName());
        specs.put("Velocidad del Procesador (GHz)", averageFreq);
        specs.put("Nucleos", processor.getPhysicalProcessorCount());
        specs.put("Capacidad del Disco Duro (GB)", diskStores.get(0).getSize() / (1024 * 1024 * 1024));
        specs.put("Version del Sistema Operativo", os.toString());
        specs.put("CPU Libre", cpuFree);
        specs.put("Memoria Libre", freeMemory);
        specs.put("Ancho de Banda Libre", bandwidthFree);
        specs.put("Disco Libre", diskFree);

        return specs;
    }

    private static void updateServerData() {
        // Actualizar datos del servidor en la tabla
        SwingUtilities.invokeLater(() -> {
            if (model != null) {
                for (int i = 0; i < model.getRowCount(); i++) {
                    if (nodeId.equals(model.getValueAt(i, 0))) {
                        Map<String, Object> specs = getSystemSpecs();
                        updateRowData(i, specs);
                        break;
                    }
                }
            }
        });
    }

    private static void checkForRoleSwitch() {
        if (model != null) {
            // Comparar rankings y decidir si es necesario un cambio de rol
            int serverScore = getMyScore();
            System.out.println("Puntuación del servidor (" + nodeId + "): " + serverScore);

            // Ordenar los clientes por puntuación
            List<ClientHandler> sortedClients = new ArrayList<>(connectedClients.values());
            sortedClients.sort((a, b) -> Integer.compare(b.getScore(), a.getScore()));

            if (!sortedClients.isEmpty()) {
                // Obtener el cliente con el mayor puntaje
                ClientHandler highestClient = sortedClients.get(0);
                backupServerId = highestClient.getClientId();
                backupServerIp = highestClient.getClientIp();

                isBackupServer = backupServerIp.equals(getLocalIp());

                // Enviar información del servidor de respaldo a los clientes
                sendBackupServerInfoToClients();

                // Verificar si hay un cliente con mejor puntaje para cambio de rol
                if (highestClient.getScore() > serverScore) {
                    nextServerId = highestClient.getClientId();
                    nextServerIp = highestClient.getClientIp();

                    // Iniciar temporizador para cambio de rol
                    final String finalHighestClientId = highestClient.getClientId();
                    final int finalHighestClientScore = highestClient.getScore();

                    System.out.println("Puntuación más alta encontrada: " + finalHighestClientId + " con puntuación " + finalHighestClientScore);

                    // Comentado para eliminar el JOptionPane
                    /*
                    SwingUtilities.invokeLater(() -> {
                        JOptionPane optionPane = new JOptionPane(
                            "El servidor tiene una puntuación baja. Cambiando al cliente " 
                            + finalHighestClientId + " en 10 segundos si el puntaje no mejora.", 
                            JOptionPane.WARNING_MESSAGE
                        );

                        JDialog dialog = optionPane.createDialog(frame, "Advertencia de cambio de rol");
                        dialog.setVisible(true);

                        new javax.swing.Timer(5000, e -> {
                            dialog.dispose();
                        }).start();
                    });
                    */

                    javax.swing.Timer timer = new javax.swing.Timer(10000, e -> {
                        int updatedScore = getMyScore(); // Obtener puntaje actualizado del servidor actual
                        if (updatedScore < finalHighestClientScore) {
                            System.out.println("Puntuación del servidor insuficiente tras 10 segundos. Cambiando al cliente: " + finalHighestClientId);
                            ClientHandler newServerHandler = connectedClients.get(finalHighestClientId);
                            if (newServerHandler != null) {
                                initiateRoleSwitch(newServerHandler); // Iniciar cambio de rol
                            } else {
                                System.out.println("El cliente seleccionado ya no está disponible.");
                            }
                        } else {
                            System.out.println("El servidor mejoró su puntaje a " + updatedScore + ". Cambio de rol cancelado.");
                        }
                    });
                    timer.setRepeats(false); // Ejecutar solo una vez
                    timer.start();
                } else {
                    // No hay cliente con mejor puntaje, no se anuncia próximo servidor para cambio de rol
                    nextServerId = null;
                    nextServerIp = null;
                }
            } else {
                backupServerId = null;
                backupServerIp = null;
                isBackupServer = false;
                nextServerId = null;
                nextServerIp = null;
            }
        }
    }

    private static void sendBackupServerInfoToClients() {
        for (ClientHandler handler : connectedClients.values()) {
            handler.sendBackupServerInfo(backupServerIp, backupServerId);
        }
    }

    private static int getMyScore() {
        // Obtener puntuación del servidor
        if (model != null) {
            for (int i = 0; i < model.getRowCount(); i++) {
                if (nodeId.equals(model.getValueAt(i, 0))) {
                    return Integer.parseInt(model.getValueAt(i, 12).toString());
                }
            }
        }
        return 0;
    }

    private static void initiateRoleSwitch(ClientHandler newServerHandler) {
        // Recopilar datos de clientes conectados
        Map<String, Object> connectedClientsData = new HashMap<>();
        List<Object[]> tableData = new ArrayList<>();
        if (model != null) {
            for (int i = 0; i < model.getRowCount(); i++) {
                Object[] row = new Object[model.getColumnCount()];
                for (int j = 0; j < model.getColumnCount(); j++) {
                    row[j] = model.getValueAt(i, j);
                }

                if (nodeId.equals(row[0])) {
                    row[1] = "Cliente";
                }

                tableData.add(row);
            }
            connectedClientsData.put("tableData", tableData);
        }

        // Enviar datos al nuevo servidor
        newServerHandler.promoteToServer(connectedClientsData);

        // Notificar a los demás clientes sobre el nuevo servidor
        notifyClientsOfNewServer(newServerHandler.getClientIp());

        // Actualizar estado a cliente
        isServer = false;

        // Detener el broadcasting
        stopBroadcasting();

        // Cerrar servidor
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        // Cerrar GUI
        SwingUtilities.invokeLater(() -> {
            if (frame != null) {
                frame.dispose();
                frame = null;
            }
        });

        // Conectarse al nuevo servidor
        serverIp = newServerHandler.getClientIp();
        connectToServer(serverIp);
    }

    private static void notifyClientsOfNewServer(String newServerIp) {
        for (ClientHandler handler : connectedClients.values()) {
            if (!handler.getClientIp().equals(newServerIp)) {
                handler.sendNewServerInfo(newServerIp, SERVER_PORT);
            }
        }
    }

    private static void updateRoleTags() {
        SwingUtilities.invokeLater(() -> {
            if (model != null) {
                // Actualizar etiqueta de rol en la tabla
                for (int i = 0; i < model.getRowCount(); i++) {
                    if (nodeId.equals(model.getValueAt(i, 0))) {
                        model.setValueAt(isServer ? "Servidor" : "Cliente", i, 1);
                        break;
                    }
                }
            }
        });
    }

    private static void addServerData() {
        // Agregar datos del servidor a la tabla
        Map<String, Object> specs = getSystemSpecs();
        int score = calculateScore(specs);

        // Verificar si el servidor ya está en la tabla
        boolean exists = false;
        for (int i = 0; i < model.getRowCount(); i++) {
            if (nodeId.equals(model.getValueAt(i, 0))) {
                updateRowData(i, specs);
                model.setValueAt("Servidor", i, 1);
                exists = true;
                break;
            }
        }

        if (!exists) {
            model.addRow(new Object[]{
                nodeId,
                "Servidor",
                specs.get("Modelo del Procesador"),
                specs.get("Velocidad del Procesador (GHz)"),
                specs.get("Nucleos"),
                specs.get("Capacidad del Disco Duro (GB)"),
                specs.get("Version del Sistema Operativo"),
                specs.get("CPU Libre"),
                specs.get("Memoria Libre"),
                specs.get("Ancho de Banda Libre"),
                specs.get("Disco Libre"),
                "CONECTADO",
                score
            });
        }
    }

    private static String loadNodeId() {
        try (BufferedReader reader = new BufferedReader(new FileReader("node_id.txt"))) {
            return reader.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    private static void saveNodeId(String id) {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter("node_id.txt"))) {
            writer.write(id);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private static void updateRowData(int row, Map<String, Object> specs) {
        String processorModel = specs.get("Modelo del Procesador").toString();
        Benchmark benchmark = benchmarks.getOrDefault(processorModel, new Benchmark(500.0, 3000.0));
        int score = calculateScore(specs);

        model.setValueAt(processorModel, row, 2);
        model.setValueAt(specs.get("Velocidad del Procesador (GHz)"), row, 3);
        model.setValueAt(specs.get("Nucleos"), row, 4);
        model.setValueAt(specs.get("Capacidad del Disco Duro (GB)"), row, 5);
        model.setValueAt(specs.get("Version del Sistema Operativo"), row, 6);
        model.setValueAt(specs.get("CPU Libre"), row, 7);
        model.setValueAt(specs.get("Memoria Libre"), row, 8);
        model.setValueAt(specs.get("Ancho de Banda Libre"), row, 9);
        model.setValueAt(specs.get("Disco Libre"), row, 10);
        model.setValueAt("CONECTADO", row, 11);
        model.setValueAt(score, row, 12);
    }

    private static int calculateScore(Map<String, Object> specs) {
        String processorModel = specs.get("Modelo del Procesador").toString();
        Benchmark benchmark = benchmarks.getOrDefault(processorModel, new Benchmark(500.0, 3000.0));
        double cpuFree = Double.parseDouble(specs.get("CPU Libre").toString());
        return (int) Math.round(calculateProcessorBenchmark(benchmark.singleThreadScore, benchmark.multiThreadScore) * (cpuFree / 100.0));
    }

    private static double calculateProcessorBenchmark(double singleThreadScore, double multiThreadScore) {
        return (singleThreadScore * 0.4) + (multiThreadScore * 0.6);
    }

    static class ClientHandler implements Runnable {
        private Socket socket;
        private String clientId;
        private String clientIp;
        private int score;
        private volatile boolean connected = true;
        private ObjectInputStream ois;
        private ObjectOutputStream oos;

        public ClientHandler(Socket socket) {
            this.socket = socket;
            this.clientIp = socket.getInetAddress().getHostAddress();
        }

        @Override
        public void run() {
            try {
                oos = new ObjectOutputStream(socket.getOutputStream());
                ois = new ObjectInputStream(socket.getInputStream());

                while (connected) {
                    Object obj = ois.readObject();
                    if (obj instanceof Map) {
                        Map<String, Object> data = (Map<String, Object>) obj;
                        handleClientData(data);
                    }
                }
            } catch (Exception e) {
                connected = false;
                System.out.println("Cliente desconectado: " + clientId);
            } finally {
                connected = false;
                try {
                    socket.close();
                } catch (IOException e) {
                    e.printStackTrace();
                }
                if (clientId != null) {
                    updateClientStatus(clientId, "DESCONECTADO");
                    connectedClients.remove(clientId);
                }
            }
        }

        private void handleClientData(Map<String, Object> data) {
            String command = (String) data.get("command");
            if ("UPDATE_SPECS".equals(command)) {
                clientId = (String) data.get("ID");
                score = calculateScore(data);

                if (!connectedClients.containsKey(clientId)) {
                    connectedClients.put(clientId, this);
                    System.out.println("Cliente " + clientId + " agregado al mapa connectedClients.");
                }

                System.out.println("Cliente " + clientId + " actualizado con puntuación: " + score);

                SwingUtilities.invokeLater(() -> {
                    if (model != null) {
                        boolean exists = false;
                        for (int i = 0; i < model.getRowCount(); i++) {
                            if (clientId.equals(model.getValueAt(i, 0))) {
                                updateRowData(i, data);
                                exists = true;
                                break;
                            }
                        }
                        if (!exists) {
                            addClientData(data);
                        }
                    }
                });
            }
        }

        private void addClientData(Map<String, Object> specs) {
            int score = calculateScore(specs);
            model.addRow(new Object[]{
                specs.get("ID"),
                "Cliente",
                specs.get("Modelo del Procesador"),
                specs.get("Velocidad del Procesador (GHz)"),
                specs.get("Nucleos"),
                specs.get("Capacidad del Disco Duro (GB)"),
                specs.get("Version del Sistema Operativo"),
                specs.get("CPU Libre"),
                specs.get("Memoria Libre"),
                specs.get("Ancho de Banda Libre"),
                specs.get("Disco Libre"),
                "CONECTADO",
                score
            });
        }

        public void promoteToServer(Map<String, Object> connectedClientsData) {
            try {
                Map<String, Object> message = new HashMap<>();
                message.put("command", "BECOME_SERVER");
                message.put("connectedClientsData", connectedClientsData);
                oos.writeObject(message);
                oos.flush();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        public void sendNewServerInfo(String newServerIp, int newServerPort) {
            try {
                Map<String, Object> message = new HashMap<>();
                message.put("command", "NEW_SERVER");
                message.put("serverIp", newServerIp);
                message.put("serverPort", newServerPort);
                oos.writeObject(message);
                oos.flush();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        public void sendBackupServerInfo(String backupServerIp, String backupServerId) {
            try {
                Map<String, Object> message = new HashMap<>();
                message.put("command", "BACKUP_SERVER_INFO");
                message.put("backupServerIp", backupServerIp);
                message.put("backupServerId", backupServerId);
                oos.writeObject(message);
                oos.flush();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        public String getClientId() {
            return clientId;
        }

        public String getClientIp() {
            return clientIp;
        }

        public int getScore() {
            return score;
        }
    }

    private static void reconnectToNewServer(String newServerIp, int newServerPort) {
        connectedToServer = false; // Actualizar estado de conexión

        // Cerrar la conexión si no está cerrada
        try {
            if (serverConnection != null && !serverConnection.isClosed()) {
                serverConnection.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        // Interrumpir el hilo que escucha del servidor
        if (serverListenerThread != null && serverListenerThread.isAlive()) {
            serverListenerThread.interrupt();
        }

        connectToServer(newServerIp);
    }

    private static void updateClientStatus(String clientId, String status) {
        SwingUtilities.invokeLater(() -> {
            if (model != null) {
                for (int i = 0; i < model.getRowCount(); i++) {
                    if (clientId.equals(model.getValueAt(i, 0))) {
                        model.setValueAt(status, i, 11);
                        if ("DESCONECTADO".equals(status)) {
                            for (int j = 2; j <= 10; j++) {
                                model.setValueAt("", i, j);
                            }
                            model.setValueAt(0, i, 12);
                        }
                        break;
                    }
                }
            }
        });
    }

    static class Benchmark {
        double singleThreadScore;
        double multiThreadScore;

        Benchmark(double singleThreadScore, double multiThreadScore) {
            this.singleThreadScore = singleThreadScore;
            this.multiThreadScore = multiThreadScore;
        }
    }
}