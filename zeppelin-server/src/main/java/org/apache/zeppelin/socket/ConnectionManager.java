/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.zeppelin.socket;


import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tags;

import org.apache.commons.lang3.StringUtils;
import org.apache.zeppelin.conf.ZeppelinConfiguration;
import org.apache.zeppelin.display.GUI;
import org.apache.zeppelin.display.Input;
import org.apache.zeppelin.notebook.Note;
import org.apache.zeppelin.notebook.NoteInfo;
import org.apache.zeppelin.notebook.NotebookImportDeserializer;
import org.apache.zeppelin.notebook.Paragraph;
import org.apache.zeppelin.notebook.AuthorizationService;
import org.apache.zeppelin.common.Message;
import org.apache.zeppelin.notebook.socket.WatcherMessage;
import org.apache.zeppelin.ticket.TicketContainer;
import org.apache.zeppelin.user.AuthenticationInfo;
import org.apache.zeppelin.util.WatcherSecurityKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.inject.Inject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manager class for managing websocket connections
 */
public class ConnectionManager {

  private static final Logger LOGGER = LoggerFactory.getLogger(ConnectionManager.class);
  private static final Gson gson = new GsonBuilder()
      .setDateFormat("yyyy-MM-dd'T'HH:mm:ssZ")
      .registerTypeAdapter(Date.class, new NotebookImportDeserializer())
      .setPrettyPrinting()
      .registerTypeAdapterFactory(Input.TypeAdapterFactory).create();

  final Queue<NotebookSocket> connectedSockets = Metrics.gaugeCollectionSize("zeppelin_connected_sockets", Tags.empty(), new ConcurrentLinkedQueue<>());
  // noteId -> connection
  final Map<String, Set<NotebookSocket>> noteSocketMap = Metrics.gaugeMapSize("zeppelin_note_sockets", Tags.empty(), new HashMap<>());
  // user -> connection
  final Map<String, Queue<NotebookSocket>> userSocketMap = Metrics.gaugeMapSize("zeppelin_user_sockets", Tags.empty(), new ConcurrentHashMap<>());

  /**
   * This is a special endpoint in the notebook websocket, Every connection in this Queue
   * will be able to watch every websocket event, it doesnt need to be listed into the map of
   * noteSocketMap. This can be used to get information about websocket traffic and watch what
   * is going on.
   */
  final Queue<NotebookSocket> watcherSockets = new ConcurrentLinkedQueue<>();

  private final HashSet<String> collaborativeModeList = Metrics.gaugeCollectionSize("zeppelin_collaborative_modes", Tags.empty(),new HashSet<>());

  private final AuthorizationService authorizationService;
  private final ZeppelinConfiguration zConf;

  @Inject
  public ConnectionManager(AuthorizationService authorizationService, ZeppelinConfiguration zConf) {
    this.authorizationService = authorizationService;
    this.zConf = zConf;
  }

  public void addConnection(NotebookSocket conn) {
    connectedSockets.add(conn);
  }

  public void removeConnection(NotebookSocket conn) {
    connectedSockets.remove(conn);
  }

  public void addNoteConnection(String noteId, NotebookSocket socket) {
    LOGGER.debug("Add connection {} to note: {}", socket, noteId);
    Map<String, Message> collaborativeUpdates = new HashMap<>();
    synchronized (socket) {
      synchronized (noteSocketMap) {
        addNoteConnectionLocked(noteId, socket, collaborativeUpdates);
      }
    }
    broadcastCollaborativeUpdates(collaborativeUpdates);
  }

  private void addNoteConnectionLocked(String noteId, NotebookSocket socket,
      Map<String, Message> collaborativeUpdates) {
    // make sure a socket relates only an single note.
    removeConnectionFromAllNoteLocked(socket, collaborativeUpdates);
    Set<NotebookSocket> sockets = noteSocketMap.computeIfAbsent(noteId, k -> new HashSet<>());
    sockets.add(socket);
    Message update = createCollaborativeStatusMessage(noteId, sockets);
    if (update != null) {
      collaborativeUpdates.put(noteId, update);
    }
  }

  public void removeNoteConnection(String noteId) {
    Set<NotebookSocket> sockets;
    synchronized (noteSocketMap) {
      sockets = noteSocketMap.remove(noteId);
    }
    if (sockets != null) {
      for (NotebookSocket socket : sockets) {
        synchronized (socket) {
          socket.invalidateNoteSubscription();
        }
      }
    }
  }

  public void removeNoteConnection(String noteId, NotebookSocket socket) {
    LOGGER.debug("Remove connection {} from note: {}", socket, noteId);
    Message collaborativeUpdate;
    synchronized (socket) {
      synchronized (noteSocketMap) {
        Set<NotebookSocket> sockets = noteSocketMap.getOrDefault(noteId, Collections.emptySet());
        collaborativeUpdate = removeNoteConnectionLocked(noteId, sockets, socket);
        // Remove empty socket collection from map
        if (sockets.isEmpty()) {
          noteSocketMap.remove(noteId);
        }
      }
    }
    if (collaborativeUpdate != null) {
      broadcast(noteId, collaborativeUpdate);
    }
  }

  private Message removeNoteConnectionLocked(String noteId, Set<NotebookSocket> sockets,
    NotebookSocket socket) {
    if (!sockets.remove(socket)) {
      return null;
    }
    socket.invalidateNoteSubscription();
    return createCollaborativeStatusMessage(noteId, sockets);
  }

  public void removeConnectionFromAllNote(NotebookSocket socket) {
    LOGGER.debug("Remove connection {} from all notes", socket);
    Map<String, Message> collaborativeUpdates = new HashMap<>();
    synchronized (socket) {
      synchronized (noteSocketMap) {
        removeConnectionFromAllNoteLocked(socket, collaborativeUpdates);
      }
    }
    broadcastCollaborativeUpdates(collaborativeUpdates);
  }

  private void removeConnectionFromAllNoteLocked(NotebookSocket socket,
      Map<String, Message> collaborativeUpdates) {
    Iterator<Entry<String, Set<NotebookSocket>>> iterator = noteSocketMap.entrySet().iterator();
    while (iterator.hasNext()) {
      Entry<String, Set<NotebookSocket>> noteSocketMapEntry = iterator.next();
      Message update = removeNoteConnectionLocked(
          noteSocketMapEntry.getKey(), noteSocketMapEntry.getValue(), socket);
      if (update != null) {
        collaborativeUpdates.put(noteSocketMapEntry.getKey(), update);
      }
      // Remove empty socket collection from map
      if (noteSocketMapEntry.getValue().isEmpty()) {
        iterator.remove();
      }
    }
  }

  public void addUserConnection(String user, NotebookSocket conn) {
    LOGGER.debug("Add user connection {} for user: {}", conn, user);
    conn.setUser(user);
    userSocketMap.compute(user, (k, connections) -> {
      Queue<NotebookSocket> queue =
          (connections == null) ? new ConcurrentLinkedQueue<>() : connections;
      queue.add(conn);
      return queue;
    });
  }

  public void removeUserConnection(String user, NotebookSocket conn) {
    LOGGER.debug("Remove user connection {} for user: {}", conn, user);
    if (user == null) {
      LOGGER.warn("Closing connection for null user");
      return;
    }
    boolean[] wasPresent = {false};
    userSocketMap.computeIfPresent(user, (k, connections) -> {
      wasPresent[0] = true;
      connections.remove(conn);
      return connections.isEmpty() ? null : connections;
    });
    if (!wasPresent[0]) {
      LOGGER.warn("Closing connection that is absent in user connections");
    }
  }

  public void removeWatcherConnection(NotebookSocket conn) {
    synchronized (watcherSockets) {
      if (watcherSockets.remove(conn)) {
        LOGGER.debug("Removed watcher connection: {}", conn);
      }
    }
  }

  public String getAssociatedNoteId(NotebookSocket socket) {
    String associatedNoteId = null;
    synchronized (noteSocketMap) {
      for (Entry<String, Set<NotebookSocket>> noteSocketMapEntry : noteSocketMap.entrySet()) {
        if (noteSocketMapEntry.getValue().contains(socket)) {
          associatedNoteId = noteSocketMapEntry.getKey();
        }
      }
    }

    return associatedNoteId;
  }

  private Message createCollaborativeStatusMessage(
      String noteId, Set<NotebookSocket> socketList) {
    if (!zConf.isZeppelinNotebookCollaborativeModeEnable()) {
      return null;
    }
    boolean collaborativeStatusNew = socketList.size() > 1;
    if (collaborativeStatusNew) {
      collaborativeModeList.add(noteId);
    } else {
      collaborativeModeList.remove(noteId);
    }

    Message message = new Message(Message.OP.COLLABORATIVE_MODE_STATUS);
    message.put("status", collaborativeStatusNew);
    if (collaborativeStatusNew) {
      HashSet<String> userList = new HashSet<>();
      for (NotebookSocket noteSocket : socketList) {
        userList.add(noteSocket.getUser());
      }
      message.put("users", userList);
    }
    return message;
  }

  private void broadcastCollaborativeUpdates(Map<String, Message> updates) {
    for (Entry<String, Message> update : updates.entrySet()) {
      broadcast(update.getKey(), update.getValue());
    }
  }


  protected String serializeMessage(Message m) {
    return gson.toJson(m);
  }

  public void broadcast(Message m) {
    String serializedMsg = serializeMessage(m);
    synchronized (connectedSockets) {
      for (NotebookSocket ns : connectedSockets) {
        try {
          ns.send(serializedMsg);
        } catch (IOException | RuntimeException e) {
          LOGGER.error("Send error: {}", m, e);
        }
      }
    }
  }

  public void broadcast(String noteId, Message m) {
    Set<NotebookSocket> sockets;
    synchronized (noteSocketMap) {
      Set<NotebookSocket> currentSockets = noteSocketMap.get(noteId);
      sockets = currentSockets == null ? null : new HashSet<>(currentSockets);
    }
    broadcastToWatchers(noteId, StringUtils.EMPTY, m);
    if (sockets == null || sockets.isEmpty()) {
      return;
    }
    Map<NotebookSocket, Long> subscriptionsToBroadcast = snapshotNoteSubscriptions(sockets);
    LOGGER.debug("SEND >> {}", m);
    String serializedMsg = serializeMessage(m);
    for (Entry<NotebookSocket, Long> subscription : subscriptionsToBroadcast.entrySet()) {
      try {
        sendIfNoteSubscriptionCurrent(noteId, subscription, serializedMsg);
      } catch (IOException | RuntimeException e) {
        LOGGER.error("socket error", e);
      }
    }
  }

  private void broadcastToWatchers(String noteId, String subject, Message message) {
    synchronized (watcherSockets) {
      if (watcherSockets.isEmpty()) {
        return;
      }
      String watcherMsg = WatcherMessage.builder(noteId)
          .subject(subject)
          .message(serializeMessage(message))
          .build()
          .toJson();
      for (NotebookSocket watcher : watcherSockets) {
        try {
          watcher.send(watcherMsg);
        } catch (IOException | RuntimeException e) {
          LOGGER.error("Cannot broadcast message to watcher", e);
        }
      }
    }
  }

  public void broadcastExcept(String noteId, Message m, NotebookSocket exclude) {
    Set<NotebookSocket> sockets;
    synchronized (noteSocketMap) {
      Set<NotebookSocket> socketSet = noteSocketMap.get(noteId);
      sockets = socketSet == null ? null : new HashSet<>(socketSet);
    }
    broadcastToWatchers(noteId, StringUtils.EMPTY, m);
    if (sockets == null || sockets.isEmpty()) {
      return;
    }
    Map<NotebookSocket, Long> subscriptionsToBroadcast = snapshotNoteSubscriptions(sockets);

    LOGGER.debug("SEND >> {}", m);
    String serializedMsg = serializeMessage(m);
    for (Entry<NotebookSocket, Long> subscription : subscriptionsToBroadcast.entrySet()) {
      NotebookSocket conn = subscription.getKey();
      if (exclude.equals(conn)) {
        continue;
      }
      try {
        sendIfNoteSubscriptionCurrent(noteId, subscription, serializedMsg);
      } catch (IOException | RuntimeException e) {
        LOGGER.error("socket error", e);
      }
    }
  }

  private Map<NotebookSocket, Long> snapshotNoteSubscriptions(Set<NotebookSocket> sockets) {
    Map<NotebookSocket, Long> subscriptions = new HashMap<>();
    for (NotebookSocket socket : sockets) {
      subscriptions.put(socket, socket.getNoteSubscriptionGeneration());
    }
    return subscriptions;
  }

  Long snapshotNoteSubscription(String noteId, NotebookSocket socket) {
    synchronized (noteSocketMap) {
      Set<NotebookSocket> sockets = noteSocketMap.get(noteId);
      if (sockets == null || !sockets.contains(socket)) {
        return null;
      }
    }
    return socket.getNoteSubscriptionGeneration();
  }

  void unicastIfNoteSubscriptionCurrent(
      String noteId, NotebookSocket socket, long subscriptionGeneration, Message message) {
    unicastIfNoteSubscriptionCurrent(
        noteId, socket, subscriptionGeneration, null, message);
  }

  void unicastIfNoteSubscriptionCurrent(
      String noteId, NotebookSocket socket, long subscriptionGeneration,
      TicketContainer.Entry expectedTicket, Message message) {
    synchronized (noteSocketMap) {
      Set<NotebookSocket> sockets = noteSocketMap.get(noteId);
      if (sockets == null || !sockets.contains(socket)) {
        return;
      }
    }

    try {
      sendIfNoteSubscriptionCurrent(
          noteId, socket, subscriptionGeneration, expectedTicket, serializeMessage(message));
    } catch (IOException | RuntimeException e) {
      LOGGER.error("socket error", e);
    }
  }

  private boolean sendIfNoteSubscriptionCurrent(
      String noteId, Entry<NotebookSocket, Long> subscription, String serializedMsg)
      throws IOException {
    return sendIfNoteSubscriptionCurrent(
        noteId, subscription.getKey(), subscription.getValue(), serializedMsg);
  }

  private boolean sendIfNoteSubscriptionCurrent(
      String noteId, NotebookSocket socket, long subscriptionGeneration, String serializedMsg)
      throws IOException {
    return sendIfNoteSubscriptionCurrent(
        noteId, socket, subscriptionGeneration, null, serializedMsg);
  }

  private boolean sendIfNoteSubscriptionCurrent(
      String noteId, NotebookSocket socket, long subscriptionGeneration,
      TicketContainer.Entry expectedTicket, String serializedMsg)
      throws IOException {
    TicketContainer.Entry expected;
    synchronized (socket) {
      if (socket.getNoteSubscriptionGeneration() != subscriptionGeneration) {
        return false;
      }
      TicketContainer.Entry boundTicket = socket.getAuthenticatedTicket();
      expected = expectedTicket == null ? boundTicket : expectedTicket;
      if (boundTicket != expected) {
        return false;
      }
      if (expected == null) {
        return false;
      }
    }

    AtomicBoolean reader = new AtomicBoolean();
    AtomicBoolean sent = new AtomicBoolean();
    AtomicReference<IOException> failure = new AtomicReference<>();
    PermissionActionWithTicket enqueue = () -> socket.runIfBoundTo(expected, () -> {
      synchronized (socket) {
        if (socket.getNoteSubscriptionGeneration() != subscriptionGeneration
            || socket.getAuthenticatedTicket() != expected) {
          return;
        }
        try {
          sent.set(socket.sendIfBoundTo(expected, serializedMsg));
        } catch (IOException e) {
          failure.set(e);
        }
      }
    }) && sent.get();

    boolean delivered;
    if (NotebookServer.JobManagerServiceType.JOB_MANAGER_PAGE.getKey().equals(noteId)) {
      reader.set(true);
      delivered = enqueue.run();
    } else {
      delivered = authorizationService.runIfReader(userAndRoles(expected), noteId, () -> {
        reader.set(true);
        return enqueue.run();
      });
    }
    if (failure.get() != null) {
      throw failure.get();
    }
    // Never acquire noteSocketMap while holding the per-note ACL barrier or socket monitor.
    if (!reader.get()
        && !NotebookServer.JobManagerServiceType.JOB_MANAGER_PAGE.getKey().equals(noteId)) {
      purgeUnauthorizedNoteConnections(noteId);
    } else if (reader.get() && !delivered) {
      removeNoteConnectionIfCurrent(noteId, socket, expected, subscriptionGeneration);
    }
    return delivered;
  }

  @FunctionalInterface
  private interface PermissionActionWithTicket {
    boolean run();
  }

  boolean subscribeAndSendIfReader(String noteId, NotebookSocket socket,
      TicketContainer.Entry expected, String serializedMessage) throws IOException {
    if (expected == null) {
      return false;
    }
    AtomicBoolean subscribed = new AtomicBoolean();
    AtomicBoolean sent = new AtomicBoolean();
    AtomicReference<IOException> failure = new AtomicReference<>();
    Map<String, Message> collaborativeUpdates = new HashMap<>();
    boolean admitted = authorizationService.runIfReader(userAndRoles(expected), noteId, () -> {
      Map<NotebookSocket, TicketContainer.Entry> denied =
          unauthorizedNoteConnections(noteId);
      return socket.runIfBoundTo(expected, () -> {
          removeUnauthorizedConnectionsLocked(noteId, denied, collaborativeUpdates);
          synchronized (socket) {
            synchronized (noteSocketMap) {
              addNoteConnectionLocked(noteId, socket, collaborativeUpdates);
            }
          }
          subscribed.set(true);
          try {
            sent.set(socket.sendIfBoundTo(expected, serializedMessage));
          } catch (IOException e) {
            failure.set(e);
          }
        }) && sent.get();
    });
    if (subscribed.get() && !admitted) {
      // Unbind can race the action after its initial identity check. Roll back the mapping only
      // after the ACL barrier and ticket use have both been released.
      removeNoteConnection(noteId, socket);
      collaborativeUpdates.clear();
    } else {
      broadcastCollaborativeUpdates(collaborativeUpdates);
    }
    if (failure.get() != null) {
      throw failure.get();
    }
    return admitted;
  }

  boolean removeConnectionFromAllNoteIfBoundTo(
      NotebookSocket socket, TicketContainer.Entry expected) {
    if (expected == null) {
      return false;
    }
    Map<String, Message> collaborativeUpdates = new HashMap<>();
    boolean removedWhileCurrent = socket.runIfBoundTo(expected, () -> {
      synchronized (socket) {
        synchronized (noteSocketMap) {
          removeConnectionFromAllNoteLocked(socket, collaborativeUpdates);
        }
      }
    });
    broadcastCollaborativeUpdates(collaborativeUpdates);
    return removedWhileCurrent;
  }

  private Set<String> userAndRoles(TicketContainer.Entry ticket) {
    Set<String> userAndRoles = new HashSet<>(ticket.getRoles());
    userAndRoles.add(ticket.getPrincipal());
    return userAndRoles;
  }

  private void removeNoteConnectionIfCurrent(String noteId, NotebookSocket socket,
      TicketContainer.Entry expected, long subscriptionGeneration) {
    Map<String, Message> collaborativeUpdates = new HashMap<>();
    synchronized (socket) {
      if (socket.getAuthenticatedTicket() != expected
          || socket.getNoteSubscriptionGeneration() != subscriptionGeneration) {
        return;
      }
      synchronized (noteSocketMap) {
        Set<NotebookSocket> sockets = noteSocketMap.get(noteId);
        if (sockets == null || !sockets.contains(socket)) {
          return;
        }
        Message update = removeNoteConnectionLocked(noteId, sockets, socket);
        if (update != null) {
          collaborativeUpdates.put(noteId, update);
        }
        if (sockets.isEmpty()) {
          noteSocketMap.remove(noteId);
        }
      }
    }
    broadcastCollaborativeUpdates(collaborativeUpdates);
  }

  private Map<NotebookSocket, TicketContainer.Entry> unauthorizedNoteConnections(
      String noteId) {
    Set<NotebookSocket> candidates;
    synchronized (noteSocketMap) {
      Set<NotebookSocket> sockets = noteSocketMap.get(noteId);
      candidates = sockets == null ? Collections.emptySet() : new HashSet<>(sockets);
    }
    Map<NotebookSocket, TicketContainer.Entry> denied = new HashMap<>();
    for (NotebookSocket candidate : candidates) {
      TicketContainer.Entry ticket = candidate.getAuthenticatedTicket();
      if (ticket == null
          || !authorizationService.hasReadPermission(userAndRoles(ticket), noteId)) {
        denied.put(candidate, ticket);
      }
    }
    return denied;
  }

  private void removeUnauthorizedConnectionsLocked(String noteId,
      Map<NotebookSocket, TicketContainer.Entry> denied,
      Map<String, Message> collaborativeUpdates) {
    for (Entry<NotebookSocket, TicketContainer.Entry> denial : denied.entrySet()) {
      NotebookSocket deniedSocket = denial.getKey();
      synchronized (deniedSocket) {
        if (deniedSocket.getAuthenticatedTicket() != denial.getValue()) {
          continue;
        }
        synchronized (noteSocketMap) {
          Set<NotebookSocket> sockets = noteSocketMap.get(noteId);
          if (sockets == null) {
            continue;
          }
          Message update = removeNoteConnectionLocked(noteId, sockets, deniedSocket);
          if (update != null) {
            collaborativeUpdates.put(noteId, update);
          }
          if (sockets.isEmpty()) {
            noteSocketMap.remove(noteId);
          }
        }
      }
    }
  }

  private void purgeUnauthorizedNoteConnections(String noteId) {
    long permissionGeneration = authorizationService.getPermissionGeneration();
    Set<NotebookSocket> candidates;
    synchronized (noteSocketMap) {
      Set<NotebookSocket> sockets = noteSocketMap.get(noteId);
      if (sockets == null || sockets.isEmpty()) {
        return;
      }
      candidates = new HashSet<>(sockets);
    }

    Map<NotebookSocket, TicketContainer.Entry> denied = new HashMap<>();
    for (NotebookSocket candidate : candidates) {
      TicketContainer.Entry ticket = candidate.getAuthenticatedTicket();
      if (ticket == null
          || !authorizationService.runIfReader(
              userAndRoles(ticket), noteId, () -> true)) {
        denied.put(candidate, ticket);
      }
    }

    Map<String, Message> collaborativeUpdates = new HashMap<>();
    boolean purged = authorizationService.runIfPermissionGeneration(
        permissionGeneration, () -> {
          removeUnauthorizedConnectionsLocked(noteId, denied, collaborativeUpdates);
          return true;
        });
    // Only the final, fully purged membership is published.
    if (purged) {
      broadcastCollaborativeUpdates(collaborativeUpdates);
    }
  }

  /**
   * Send websocket message to all connections regardless of notebook id.
   */
  public void broadcastToAllConnections(String serialized) {
    broadcastToAllConnectionsExcept(null, serialized);
  }

  public void broadcastToAllConnectionsExcept(NotebookSocket exclude, String serializedMsg) {
    synchronized (connectedSockets) {
      for (NotebookSocket conn : connectedSockets) {
        if (exclude != null && exclude.equals(conn)) {
          continue;
        }

        try {
          conn.send(serializedMsg);
        } catch (IOException | RuntimeException e) {
          LOGGER.error("Cannot broadcast message to conn", e);
        }
      }
    }
  }

  public Set<String> getConnectedUsers() {
    Set<String> connectedUsers = new HashSet<>();
    for (NotebookSocket notebookSocket : connectedSockets) {
      connectedUsers.add(notebookSocket.getUser());
    }
    return connectedUsers;
  }


  public void multicastToUser(String user, Message m) {
    Queue<NotebookSocket> connections = userSocketMap.get(user);
    if (connections == null) {
      LOGGER.warn("Multicasting to user {} that is not in connections map", user);
      return;
    }

    String serializedMsg = serializeMessage(m);
    for (NotebookSocket conn : connections) {
      try {
        conn.send(serializedMsg);
      } catch (IOException | RuntimeException e) {
        LOGGER.error("socket error", e);
      }
      broadcastToWatchers(StringUtils.EMPTY, StringUtils.EMPTY, m);
    }
  }

  public void multicastToUser(String user, String noteId, Message m) {
    Queue<NotebookSocket> connections = userSocketMap.get(user);
    if (connections == null) {
      LOGGER.warn("Multicasting to user {} that is not in connections map", user);
      return;
    }

    Set<NotebookSocket> subscribedConnections = new HashSet<>();
    synchronized (noteSocketMap) {
      Set<NotebookSocket> noteConnections = noteSocketMap.get(noteId);
      if (noteConnections == null || noteConnections.isEmpty()) {
        return;
      }
      for (NotebookSocket connection : connections) {
        if (noteConnections.contains(connection)) {
          subscribedConnections.add(connection);
        }
      }
    }
    Map<NotebookSocket, Long> subscriptions =
        snapshotNoteSubscriptions(subscribedConnections);

    String serializedMsg = serializeMessage(m);
    for (Entry<NotebookSocket, Long> subscription : subscriptions.entrySet()) {
      try {
        sendIfNoteSubscriptionCurrent(noteId, subscription, serializedMsg);
      } catch (IOException | RuntimeException e) {
        LOGGER.error("socket error", e);
      }
      broadcastToWatchers(noteId, user, m);
    }
  }

  public void unicast(Message m, NotebookSocket conn) {
    try {
      conn.send(serializeMessage(m));
    } catch (IOException | RuntimeException e) {
      LOGGER.error("socket error", e);
    }
    broadcastToWatchers(StringUtils.EMPTY, StringUtils.EMPTY, m);
  }

  public void unicastParagraph(Note note, Paragraph p, String user, String msgId) {
    if (!note.isPersonalizedMode() || p == null || user == null) {
      return;
    }

    Message m = new Message(Message.OP.PARAGRAPH).withMsgId(msgId).put("paragraph", p);
    multicastToUser(user, note.getId(), m);
  }

  public interface UserIterator {
    void handleUser(String user, Set<String> userAndRoles);
  }

  public void forAllUsers(UserIterator iterator) {
    for (String user : userSocketMap.keySet()) {
      Set<String> userAndRoles = new HashSet<>(authorizationService.getRoles(user));
      userAndRoles.add(user);
      iterator.handleUser(user, userAndRoles);
    }
  }

  interface UserTicketIterator {
    void handleUser(String user, NotebookSocket connection,
        TicketContainer.Entry ticket, Set<String> userAndRoles);
  }

  void forAllUsersWithTickets(UserTicketIterator iterator) {
    for (String user : userSocketMap.keySet()) {
      Queue<NotebookSocket> connections = userSocketMap.get(user);
      if (connections == null) {
        continue;
      }
      for (NotebookSocket connection : connections) {
        TicketContainer.Entry ticket = connection.getAuthenticatedTicket();
        if (ticket != null) {
          iterator.handleUser(user, connection, ticket, userAndRoles(ticket));
        }
      }
    }
  }

  void unicastIfTicketCurrent(
      String user, NotebookSocket connection, TicketContainer.Entry ticket, Message message) {
    if (unicastSerializedIfTicketCurrent(
        user, connection, ticket, serializeMessage(message))) {
      broadcastToWatchers(StringUtils.EMPTY, user, message);
    }
  }

  boolean unicastSerializedIfTicketCurrent(
      String user, NotebookSocket connection, TicketContainer.Entry ticket,
      String serializedMessage) {
    Queue<NotebookSocket> connections = userSocketMap.get(user);
    if (connections == null || !connections.contains(connection)) {
      return false;
    }

    try {
      return connection.sendIfBoundTo(ticket, serializedMessage);
    } catch (IOException | RuntimeException e) {
      LOGGER.error("socket error", e);
      return false;
    }
  }

  public void broadcastNoteListExcept(List<NoteInfo> notesInfo,
                                      AuthenticationInfo subject) {
    forAllUsersWithTickets((user, connection, ticket, userAndRoles) -> {
      if (subject.getUser().equals(user)) {
        return;
      }
      for (int attempt = 0; attempt < 2; attempt++) {
        long permissionGeneration = authorizationService.getPermissionGeneration();
        List<NoteInfo> visibleNotes = new ArrayList<>();
        for (NoteInfo noteInfo : notesInfo) {
          if (authorizationService.isReaderForDelivery(noteInfo.getId(), userAndRoles)) {
            visibleNotes.add(noteInfo);
          }
        }
        String serializedMessage = serializeMessage(
            new Message(Message.OP.NOTES_INFO).put("notes", visibleNotes));
        if (authorizationService.runIfPermissionGeneration(permissionGeneration, () ->
            unicastSerializedIfTicketCurrent(
                user, connection, ticket, serializedMessage))) {
          return;
        }
      }
    });
  }

  public void broadcastNote(Note note) {
    broadcast(note.getId(), new Message(Message.OP.NOTE).put("note", note));
  }

  public void broadcastParagraph(Note note, Paragraph p) {
    broadcastNoteForms(note);

    if (note.isPersonalizedMode()) {
      broadcastParagraphs(p.getUserParagraphMap());
    } else {
      broadcast(note.getId(), new Message(Message.OP.PARAGRAPH).put("paragraph", p));
    }
  }

  public void broadcastParagraphs(Map<String, Paragraph> userParagraphMap) {
    if (null != userParagraphMap) {
      for (Entry<String, Paragraph> userParagraphEntry : userParagraphMap.entrySet()) {
        Paragraph paragraph = userParagraphEntry.getValue();
        if (paragraph == null || paragraph.getNote() == null) {
          LOGGER.warn("Skipping personalized paragraph without an owning note");
          continue;
        }
        multicastToUser(userParagraphEntry.getKey(), paragraph.getNote().getId(),
            new Message(Message.OP.PARAGRAPH).put("paragraph", paragraph));
      }
    }
  }

  private void broadcastNoteForms(Note note) {
    GUI formsSettings = new GUI();
    formsSettings.setForms(note.getNoteForms());
    formsSettings.setParams(note.getNoteParams());
    broadcast(note.getId(), new Message(Message.OP.SAVE_NOTE_FORMS)
        .put("formsData", formsSettings));
  }

  public void switchConnectionToWatcher(NotebookSocket conn) {
    if (!isSessionAllowedToSwitchToWatcher(conn)) {
      LOGGER.error("Cannot switch this client to watcher, invalid security key");
      return;
    }
    LOGGER.info("Going to add {} to watcher socket", conn);
    // add the connection to the watcher.
    if (watcherSockets.contains(conn)) {
      LOGGER.info("connection already present in the watcher");
      return;
    }
    watcherSockets.add(conn);

    // remove this connection from regular zeppelin ws usage.
    removeConnection(conn);
    removeConnectionFromAllNote(conn);
    removeUserConnection(conn.getUser(), conn);
  }

  private boolean isSessionAllowedToSwitchToWatcher(NotebookSocket notebookSocket) {
    String watcherSecurityKey = notebookSocket.getHeader(WatcherSecurityKey.HTTP_HEADER);
    return !(StringUtils.isBlank(watcherSecurityKey) || !watcherSecurityKey
        .equals(WatcherSecurityKey.getKey()));
  }
}
