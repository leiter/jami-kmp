//
//  JamiBridgeWrapper.h
//  GetTogether
//
//  Objective-C header for Kotlin cinterop
//  This provides the bridge between Swift/ObjC and Kotlin Multiplatform
//

#import <Foundation/Foundation.h>
#import <CoreVideo/CoreVideo.h>
#import <AVFoundation/AVFoundation.h>

NS_ASSUME_NONNULL_BEGIN

// =============================================================================
// Enums
// =============================================================================

typedef NS_ENUM(NSInteger, JBRegistrationState) {
    JBRegistrationStateUnregistered,
    JBRegistrationStateTrying,
    JBRegistrationStateRegistered,
    JBRegistrationStateErrorGeneric,
    JBRegistrationStateErrorAuth,
    JBRegistrationStateErrorNetwork,
    JBRegistrationStateErrorHost,
    JBRegistrationStateErrorServiceUnavailable,
    JBRegistrationStateErrorNeedMigration,
    JBRegistrationStateInitializing
};

typedef NS_ENUM(NSInteger, JBCallState) {
    JBCallStateInactive,
    JBCallStateIncoming,
    JBCallStateConnecting,
    JBCallStateRinging,
    JBCallStateCurrent,
    JBCallStateHungup,
    JBCallStateBusy,
    JBCallStateFailure,
    JBCallStateHold,
    JBCallStateUnhold,
    JBCallStateOver
};

typedef NS_ENUM(NSInteger, JBLookupState) {
    JBLookupStateSuccess,
    JBLookupStateNotFound,
    JBLookupStateInvalid,
    JBLookupStateError
};

typedef NS_ENUM(NSInteger, JBMemberRole) {
    JBMemberRoleAdmin,
    JBMemberRoleMember,
    JBMemberRoleInvited,
    JBMemberRoleBanned
};

typedef NS_ENUM(NSInteger, JBConferenceLayout) {
    JBConferenceLayoutGrid,
    JBConferenceLayoutOneBig,
    JBConferenceLayoutOneBigSmall
};

typedef NS_ENUM(NSInteger, JBMemberEventType) {
    JBMemberEventTypeJoin,
    JBMemberEventTypeLeave,
    JBMemberEventTypeBan,
    JBMemberEventTypeUnban
};

// =============================================================================
// Data Classes
// =============================================================================

@interface JBContact : NSObject
@property (nonatomic, copy) NSString *uri;
@property (nonatomic, copy) NSString *displayName;
@property (nonatomic, copy, nullable) NSString *avatarPath;
@property (nonatomic, assign) BOOL isConfirmed;
@property (nonatomic, assign) BOOL isBanned;
@end

@interface JBTrustRequest : NSObject
@property (nonatomic, copy) NSString *from;
@property (nonatomic, copy) NSString *conversationId;
@property (nonatomic, strong) NSData *payload;
@property (nonatomic, assign) int64_t received;
@end

@interface JBConversationMember : NSObject
@property (nonatomic, copy) NSString *uri;
@property (nonatomic, assign) JBMemberRole role;
@end

@interface JBConversationRequest : NSObject
@property (nonatomic, copy) NSString *conversationId;
@property (nonatomic, copy) NSString *from;
@property (nonatomic, strong) NSDictionary<NSString *, NSString *> *metadata;
@property (nonatomic, assign) int64_t received;
@end

@interface JBLookupResult : NSObject
@property (nonatomic, copy) NSString *address;
@property (nonatomic, copy) NSString *name;
@property (nonatomic, assign) JBLookupState state;
@end

@interface JBFileTransferInfo : NSObject
@property (nonatomic, copy) NSString *fileId;
@property (nonatomic, copy) NSString *path;
@property (nonatomic, copy) NSString *displayName;
@property (nonatomic, assign) int64_t totalSize;
@property (nonatomic, assign) int64_t progress;
@property (nonatomic, assign) int64_t bytesPerSecond;
@property (nonatomic, copy) NSString *author;
@property (nonatomic, assign) int flags;
@end

@interface JBSwarmMessage : NSObject
@property (nonatomic, copy) NSString *messageId;
@property (nonatomic, copy) NSString *type;
@property (nonatomic, copy) NSString *author;
@property (nonatomic, strong) NSDictionary<NSString *, NSString *> *body;
@property (nonatomic, strong) NSArray<NSDictionary<NSString *, NSString *> *> *reactions;
@property (nonatomic, strong) NSArray<NSDictionary<NSString *, NSString *> *> *editions;
@property (nonatomic, assign) int64_t timestamp;
@property (nonatomic, copy, nullable) NSString *replyTo;
/// The previous message in the linearized history (libjami SwarmMessage::linearizedParent).
/// Not the reply target: history is chained by this id.
@property (nonatomic, copy) NSString *linearizedParent;
@property (nonatomic, strong) NSDictionary<NSString *, NSNumber *> *status;
@end

// =============================================================================
// Delegate Protocol - Callbacks from daemon to Kotlin
// =============================================================================

@protocol JamiBridgeDelegate <NSObject>

@optional

// Account Events
- (void)onAccountsChanged;

/// state is the daemon's own string ("REGISTERED", "READY", "ERROR_EXIST_STUN", …), as Android
/// receives it; the old enum round trip turned unknown states into ERROR_GENERIC.
- (void)onRegistrationStateChanged:(NSString *)accountId
                             state:(NSString *)state
                              code:(int)code
                            detail:(NSString *)detail;

- (void)onAccountDetailsChanged:(NSString *)accountId
                        details:(NSDictionary<NSString *, NSString *> *)details;

- (void)onProfileReceived:(NSString *)accountId
                     from:(NSString *)from
              displayName:(NSString *)displayName
               avatarPath:(nullable NSString *)avatarPath;

- (void)onNameRegistrationEnded:(NSString *)accountId
                          state:(int)state
                           name:(NSString *)name;

- (void)onRegisteredNameFound:(NSString *)accountId
                  requestName:(NSString *)requestName
                        state:(JBLookupState)state
                      address:(NSString *)address
                         name:(NSString *)name;

- (void)onKnownDevicesChanged:(NSString *)accountId
                      devices:(NSDictionary<NSString *, NSString *> *)devices;

// Call Events
- (void)onIncomingCall:(NSString *)accountId
                callId:(NSString *)callId
                peerId:(NSString *)peerId
       peerDisplayName:(NSString *)peerDisplayName
             mediaList:(NSArray<NSDictionary<NSString *, NSString *> *> *)mediaList;

- (void)onCallStateChanged:(NSString *)accountId
                    callId:(NSString *)callId
                     state:(JBCallState)state
                      code:(int)code;

- (void)onMediaChangeRequested:(NSString *)accountId
                        callId:(NSString *)callId
                     mediaList:(NSArray<NSDictionary<NSString *, NSString *> *> *)mediaList;

- (void)onAudioMuted:(NSString *)callId muted:(BOOL)muted;

- (void)onVideoMuted:(NSString *)callId muted:(BOOL)muted;

- (void)onPeerHold:(NSString *)callId holding:(BOOL)holding;

- (void)onInCallMessage:(NSString *)accountId
                 callId:(NSString *)callId
                   from:(NSString *)from
               messages:(NSDictionary<NSString *, NSString *> *)messages;

- (void)onConnectionUpdate:(NSString *)callId state:(int)state;

- (void)onRemoteRecordingChanged:(NSString *)callId
                         peerUri:(NSString *)peerUri
                       recording:(BOOL)recording;

- (void)onConversationError:(NSString *)accountId
             conversationId:(NSString *)conversationId
                       code:(int)code
                    message:(NSString *)message;

- (void)onNewServerSubscriptionRequest:(NSString *)remoteUri;

- (void)onPresenceServerError:(NSString *)accountId
                        error:(NSString *)error
                      message:(NSString *)message;

- (void)onPresenceSubscriptionStateChanged:(NSString *)accountId
                                  buddyUri:(NSString *)buddyUri
                                     state:(int)state;

- (void)onNearbyPeerNotification:(NSString *)accountId
                          peerId:(NSString *)peerId
                           state:(int)state
                     displayName:(NSString *)displayName;

- (void)onConferenceCreated:(NSString *)accountId
             conversationId:(NSString *)conversationId
               conferenceId:(NSString *)conferenceId;

- (void)onConferenceChanged:(NSString *)accountId
               conferenceId:(NSString *)conferenceId
                      state:(NSString *)state;

- (void)onConferenceRemoved:(NSString *)accountId
               conferenceId:(NSString *)conferenceId;

- (void)onConferenceInfoUpdated:(NSString *)conferenceId
               participantInfos:(NSArray<NSDictionary<NSString *, NSString *> *> *)participantInfos;

// Conversation Events
- (void)onConversationReady:(NSString *)accountId
             conversationId:(NSString *)conversationId;

- (void)onConversationRemoved:(NSString *)accountId
               conversationId:(NSString *)conversationId;

- (void)onConversationRequestReceived:(NSString *)accountId
                       conversationId:(NSString *)conversationId
                             metadata:(NSDictionary<NSString *, NSString *> *)metadata;

- (void)onMessageReceived:(NSString *)accountId
           conversationId:(NSString *)conversationId
                  message:(JBSwarmMessage *)message;

- (void)onMessageUpdated:(NSString *)accountId
          conversationId:(NSString *)conversationId
                 message:(JBSwarmMessage *)message;

- (void)onMessagesLoaded:(int)requestId
               accountId:(NSString *)accountId
          conversationId:(NSString *)conversationId
                messages:(NSArray<JBSwarmMessage *> *)messages
             permissions:(NSArray<NSString *> *)permissions;

- (void)onConversationMemberEvent:(NSString *)accountId
                   conversationId:(NSString *)conversationId
                        memberUri:(NSString *)memberUri
                            event:(int)event;  // raw daemon code: 0 add, 1 join, 2 remove, 3 ban, 4 unban

- (void)onComposingStatusChanged:(NSString *)accountId
                  conversationId:(NSString *)conversationId
                            from:(NSString *)from
                     isComposing:(BOOL)isComposing;

- (void)onConversationProfileUpdated:(NSString *)accountId
                      conversationId:(NSString *)conversationId
                             profile:(NSDictionary<NSString *, NSString *> *)profile;

// =============================================================================
// Account state (added: these signals were subscribed by the daemon but never
// surfaced to Kotlin, so the corresponding DaemonCallbacks methods never fired)
// =============================================================================

- (void)onVolatileAccountDetailsChanged:(NSString *)accountId
                                details:(NSDictionary<NSString *, NSString *> *)details;

- (void)onAccountProfileReceived:(NSString *)accountId
                     displayName:(NSString *)displayName
                       userPhoto:(NSString *)userPhoto;

- (void)onDeviceRevocationEnded:(NSString *)accountId
                       deviceId:(NSString *)deviceId
                          state:(int)state;

- (void)onAddDeviceStateChanged:(NSString *)accountId
                           opId:(uint32_t)opId
                          state:(int)state
                        details:(NSDictionary<NSString *, NSString *> *)details;

- (void)onMigrationEnded:(NSString *)accountId state:(NSString *)state;

/// Device-linking progress on the device being linked (jami-auth import): token available,
/// connecting, authenticating (password needed), in progress, done — with an error in details.
- (void)onDeviceAuthStateChanged:(NSString *)accountId
                           state:(int)state
                         details:(NSDictionary<NSString *, NSString *> *)details;

// =============================================================================
// Messaging
// =============================================================================

- (void)onIncomingAccountMessage:(NSString *)accountId
                            from:(NSString *)from
                       messageId:(NSString *)messageId
                        payloads:(NSDictionary<NSString *, NSString *> *)payloads;

- (void)onAccountMessageStatusChanged:(NSString *)accountId
                       conversationId:(NSString *)conversationId
                                 peer:(NSString *)peer
                            messageId:(NSString *)messageId
                                state:(int)state;

- (void)onDataTransferEvent:(NSString *)accountId
             conversationId:(NSString *)conversationId
              interactionId:(NSString *)interactionId
                     fileId:(NSString *)fileId
                  eventCode:(int)eventCode;

// =============================================================================
// Search
// =============================================================================

- (void)onUserSearchEnded:(NSString *)accountId
                    state:(int)state
                    query:(NSString *)query
                  results:(NSArray<NSDictionary<NSString *, NSString *> *> *)results;

- (void)onMessagesFound:(uint32_t)requestId
              accountId:(NSString *)accountId
         conversationId:(NSString *)conversationId
               messages:(NSArray<NSDictionary<NSString *, NSString *> *> *)messages;

// =============================================================================
// Conversation
// =============================================================================

- (void)onConversationPreferencesUpdated:(NSString *)accountId
                          conversationId:(NSString *)conversationId
                             preferences:(NSDictionary<NSString *, NSString *> *)preferences;

- (void)onConversationRequestDeclined:(NSString *)accountId
                       conversationId:(NSString *)conversationId;

- (void)onActiveCallsChanged:(NSString *)accountId
              conversationId:(NSString *)conversationId
                 activeCalls:(NSArray<NSDictionary<NSString *, NSString *> *> *)activeCalls;

// =============================================================================
// Video sinks
//
// Prerequisites for the video rendering pipeline. The daemon announces a sink
// here; nothing renders from it yet, but without these the Kotlin side is never
// told a remote video stream exists.
// =============================================================================

- (void)onDecodingStarted:(NSString *)sinkId
                  shmPath:(NSString *)shmPath
                    width:(int)width
                   height:(int)height
                  isMixer:(BOOL)isMixer;

- (void)onDecodingStopped:(NSString *)sinkId
                  shmPath:(NSString *)shmPath
                  isMixer:(BOOL)isMixer;

/// The daemon wants frames from a capture device (`VideoSignal::StartCapture`).
/// `device` is the name the device was registered under with `addVideoDevice:`.
- (void)onStartCapture:(NSString *)device;

/// The daemon no longer needs frames from `device` (`VideoSignal::StopCapture`).
- (void)onStopCapture:(NSString *)device;

- (void)onReactionAdded:(NSString *)accountId
         conversationId:(NSString *)conversationId
              messageId:(NSString *)messageId
               reaction:(NSDictionary<NSString *, NSString *> *)reaction;

- (void)onReactionRemoved:(NSString *)accountId
           conversationId:(NSString *)conversationId
                messageId:(NSString *)messageId
               reactionId:(NSString *)reactionId;

// Contact Events
- (void)onContactAdded:(NSString *)accountId
                   uri:(NSString *)uri
             confirmed:(BOOL)confirmed;

- (void)onContactRemoved:(NSString *)accountId
                     uri:(NSString *)uri
                  banned:(BOOL)banned;

- (void)onIncomingTrustRequest:(NSString *)accountId
                conversationId:(NSString *)conversationId
                          from:(NSString *)from
                       payload:(NSData *)payload
                      received:(int64_t)received;

// PresenceSignal::NewBuddyNotification, with the status and the line status (the presence
// note) as the daemon sends them. Replaces the former onPresenceChanged:uri:isOnline:, which
// reduced the status to a bool and dropped the note.
- (void)onNewBuddyNotification:(NSString *)accountId
                      buddyUri:(NSString *)buddyUri
                        status:(int)status
                    lineStatus:(NSString *)lineStatus;

// Local call recording started (state != 0) or stopped (CallSignal::RecordingStateChanged).
- (void)onRecordingStateChanged:(NSString *)callId state:(int)state;

// Linear audio level between 0 and 1 for a device id or call id, while metering is on
// (setAudioMeterState). Fires often; the handler must stay cheap.
- (void)onAudioMeter:(NSString *)audioId level:(float)level;

// Configuration signals (notifications mini-plan F2).
- (void)onVolumeChanged:(NSString *)device value:(double)value;
- (void)onErrorAlert:(int)alert;
- (void)onStunStatusFailed:(NSString *)accountId;
- (void)onHardwareDecodingChanged:(BOOL)enabled;
- (void)onHardwareEncodingChanged:(BOOL)enabled;
- (void)onDaemonMessageSend:(NSString *)message;

// =============================================================================
// Certificates
// =============================================================================

- (void)onCertificatePinned:(NSString *)certId;

- (void)onCertificatePathPinned:(NSString *)path
                        certIds:(NSArray<NSString *> *)certIds;

- (void)onCertificateExpired:(NSString *)certId;

- (void)onCertificateStateChanged:(NSString *)accountId
                           certId:(NSString *)certId
                            state:(NSString *)state;

// Collaborative documents. An empty update means "a closed replica changed", not an edit.
- (void)onCollaborativeDocumentUpdate:(NSString *)accountId
                       conversationId:(NSString *)conversationId
                           documentId:(NSString *)documentId
                               update:(NSData *)update;
- (void)onCollaborativeAwarenessChanged:(NSString *)accountId
                         conversationId:(NSString *)conversationId
                             documentId:(NSString *)documentId
                                 peerId:(NSString *)peerId
                               clientId:(uint64_t)clientId
                                  state:(NSString *)state;
- (void)onCollaborativeParticipantLeft:(NSString *)accountId
                        conversationId:(NSString *)conversationId
                            documentId:(NSString *)documentId
                                peerId:(NSString *)peerId
                              clientId:(uint64_t)clientId;
- (void)onCollaborativeDocumentRenamed:(NSString *)accountId
                        conversationId:(NSString *)conversationId
                            documentId:(NSString *)documentId
                                  name:(NSString *)name;
- (void)onCollaborativeDocumentRemoved:(NSString *)accountId
                        conversationId:(NSString *)conversationId
                            documentId:(NSString *)documentId
                            everywhere:(BOOL)everywhere;
- (void)onCollaborativeAttachmentAdded:(NSString *)accountId
                        conversationId:(NSString *)conversationId
                            documentId:(NSString *)documentId
                          attachmentId:(NSString *)attachmentId;
- (void)onCollaborativeDocumentReplicated:(NSString *)accountId
                           conversationId:(NSString *)conversationId
                               documentId:(NSString *)documentId
                                   stored:(BOOL)stored;

@end

// =============================================================================
// Main Bridge Interface
// =============================================================================

@interface JamiBridgeWrapper : NSObject

/// Singleton instance
+ (instancetype)shared;

/// Delegate for receiving callbacks
@property (nonatomic, weak, nullable) id<JamiBridgeDelegate> delegate;

// =========================================================================
// Daemon Lifecycle (4 methods)
// =========================================================================

- (void)initDaemonWithDataPath:(NSString *)dataPath;
- (void)startDaemon;
- (void)stopDaemon;
- (BOOL)isDaemonRunning;

// Tells the daemon the network changed so it re-resolves its connections.
- (void)connectivityChanged;

// =========================================================================
// Account Management (14 methods)
// =========================================================================

- (NSString *)createAccountWithDisplayName:(NSString *)displayName
                                  password:(NSString *)password;

- (NSString *)importAccountFromArchive:(NSString *)archivePath
                              password:(NSString *)password;

- (BOOL)exportAccount:(NSString *)accountId
    toDestinationPath:(NSString *)destinationPath
         withPassword:(NSString *)password;

/// libjami::exportToFile with its scheme ("password", "key", or "" for none). Without the scheme a
/// password-protected account fails to export.
- (BOOL)exportAccount:(NSString *)accountId
    toDestinationPath:(NSString *)destinationPath
               scheme:(NSString *)scheme
         withPassword:(NSString *)password;

/// libjami::addAccount with the caller's details unchanged (Account.archivePath for an archive
/// import, Account.archiveURL = "jami-auth" for device linking, SIP accounts, template values).
- (NSString *)addAccount:(NSDictionary<NSString *, NSString *> *)details;

/// libjami::sendRegister — persists Account.enable, unlike setAccountActive.
- (void)sendRegister:(NSString *)accountId enable:(BOOL)enable;

- (void)deleteAccount:(NSString *)accountId;

- (NSArray<NSString *> *)getAccountIds;

- (NSDictionary<NSString *, NSString *> *)getAccountDetails:(NSString *)accountId;

- (NSDictionary<NSString *, NSString *> *)getVolatileAccountDetails:(NSString *)accountId;

- (void)setAccountDetails:(NSString *)accountId
                  details:(NSDictionary<NSString *, NSString *> *)details;

- (void)setAccountActive:(NSString *)accountId active:(BOOL)active;
/// shutdownConnections closes every peer connection too, as jami-client-ios does on background.
- (void)setAccountActive:(NSString *)accountId active:(BOOL)active shutdownConnections:(BOOL)shutdownConnections;

- (void)updateProfile:(NSString *)accountId
          displayName:(NSString *)displayName
           avatarPath:(nullable NSString *)avatarPath;

/// Full libjami::updateProfile passthrough, matching the Android JNI call.
/// flag: 0 = avatar is a file path, 1 = avatar is base64 image data, 2 = remove the avatar.
/// fileType is the vCard PHOTO TYPE; empty means "leave the avatar unchanged".
- (void)updateProfile:(NSString *)accountId
          displayName:(NSString *)displayName
               avatar:(NSString *)avatar
             fileType:(NSString *)fileType
                 flag:(int)flag;

- (BOOL)registerName:(NSString *)accountId
                name:(NSString *)name
            password:(NSString *)password;

- (BOOL)registerName:(NSString *)accountId
                name:(NSString *)name
              scheme:(NSString *)scheme
            password:(NSString *)password;

- (nullable JBLookupResult *)lookupName:(NSString *)accountId name:(NSString *)name;

- (nullable JBLookupResult *)lookupAddress:(NSString *)accountId address:(NSString *)address;

- (NSDictionary<NSString *, NSString *> *)getAccountTemplate:(NSString *)accountType;

- (NSDictionary<NSString *, NSString *> *)getKnownRingDevices:(NSString *)accountId;

- (BOOL)changeAccountPassword:(NSString *)accountId
                  oldPassword:(NSString *)oldPassword
                  newPassword:(NSString *)newPassword;

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getCredentials:(NSString *)accountId;

- (void)setCredentials:(NSString *)accountId
           credentials:(NSArray<NSDictionary<NSString *, NSString *> *> *)credentials;

- (void)setAccountsOrder:(NSString *)order;

- (BOOL)searchUser:(NSString *)accountId query:(NSString *)query;

- (BOOL)cancelMessage:(NSString *)accountId messageId:(uint64_t)messageId;

- (BOOL)revokeDevice:(NSString *)accountId deviceId:(NSString *)deviceId scheme:(NSString *)scheme password:(NSString *)password;

- (int32_t)addDevice:(NSString *)accountId uri:(NSString *)uri;

- (BOOL)confirmAddDevice:(NSString *)accountId opId:(uint32_t)opId;

- (BOOL)cancelAddDevice:(NSString *)accountId opId:(uint32_t)opId;

- (BOOL)provideAccountAuthentication:(NSString *)accountId password:(NSString *)password scheme:(NSString *)scheme;

// =========================================================================
// Contact Management (8 methods)
// =========================================================================

- (NSArray<JBContact *> *)getContacts:(NSString *)accountId;

- (void)addContact:(NSString *)accountId uri:(NSString *)uri;

- (void)removeContact:(NSString *)accountId uri:(NSString *)uri ban:(BOOL)ban;

- (NSDictionary<NSString *, NSString *> *)getContactDetails:(NSString *)accountId
                                                        uri:(NSString *)uri;

- (void)acceptTrustRequest:(NSString *)accountId uri:(NSString *)uri;

- (void)discardTrustRequest:(NSString *)accountId uri:(NSString *)uri;

/// Sends [uri] a contact invitation carrying [payload] (our vCard). addContact alone only records
/// the peer locally; this is what puts the request in the peer's DHT inbox.
- (void)sendTrustRequest:(NSString *)accountId uri:(NSString *)uri payload:(NSData *)payload;

- (NSArray<JBTrustRequest *> *)getTrustRequests:(NSString *)accountId;

- (void)subscribeBuddy:(NSString *)accountId uri:(NSString *)uri flag:(BOOL)flag;

// libjami::publish — our own presence and its status note.
- (void)publishPresence:(NSString *)accountId status:(BOOL)status note:(NSString *)note;

// =========================================================================
// Conversation Management (11 methods)
// =========================================================================

- (NSArray<NSString *> *)getConversations:(NSString *)accountId;

- (NSString *)startConversation:(NSString *)accountId;

- (void)removeConversation:(NSString *)accountId conversationId:(NSString *)conversationId;

- (NSDictionary<NSString *, NSString *> *)getConversationInfo:(NSString *)accountId
                                               conversationId:(NSString *)conversationId;

- (void)updateConversationInfo:(NSString *)accountId
                conversationId:(NSString *)conversationId
                          info:(NSDictionary<NSString *, NSString *> *)info;

- (NSArray<JBConversationMember *> *)getConversationMembers:(NSString *)accountId
                                             conversationId:(NSString *)conversationId;

/// The daemon's member maps unchanged ("uri", "role" as "admin"/"member"/"invited"/"banned"/
/// "left", "lastDisplayed", …), as Android receives them.
- (NSArray<NSDictionary<NSString *, NSString *> *> *)getConversationMemberMaps:(NSString *)accountId
                                                                conversationId:(NSString *)conversationId;

- (void)addConversationMember:(NSString *)accountId
               conversationId:(NSString *)conversationId
                   contactUri:(NSString *)contactUri;

- (void)removeConversationMember:(NSString *)accountId
                  conversationId:(NSString *)conversationId
                      contactUri:(NSString *)contactUri;

- (void)acceptConversationRequest:(NSString *)accountId
                   conversationId:(NSString *)conversationId;

- (void)declineConversationRequest:(NSString *)accountId
                    conversationId:(NSString *)conversationId;

- (NSArray<JBConversationRequest *> *)getConversationRequests:(NSString *)accountId;

// =========================================================================
// Messaging (4 methods)
// =========================================================================

- (NSString *)sendMessage:(NSString *)accountId
           conversationId:(NSString *)conversationId
                  message:(NSString *)message
                  replyTo:(nullable NSString *)replyTo
                     flag:(int)flag;  // 0 message/reply, 1 edit, 2 reaction

- (int)loadConversationMessages:(NSString *)accountId
                 conversationId:(NSString *)conversationId
                    fromMessage:(NSString *)fromMessage
                          count:(int)count;

- (uint32_t)loadSwarmUntil:(NSString *)accountId
            conversationId:(NSString *)conversationId
               fromMessage:(NSString *)fromMessage
                 toMessage:(NSString *)toMessage;

- (uint32_t)searchConversation:(NSString *)accountId
                conversationId:(NSString *)conversationId
                        author:(NSString *)author
                        lastId:(NSString *)lastId
                   regexSearch:(NSString *)regexSearch
                          type:(NSString *)type
                         after:(int64_t)after
                        before:(int64_t)before
                     maxResult:(uint32_t)maxResult
                          flag:(int32_t)flag;

- (void)setIsComposing:(NSString *)accountId
        conversationId:(NSString *)conversationId
           isComposing:(BOOL)isComposing;

- (void)setMessageDisplayed:(NSString *)accountId
             conversationId:(NSString *)conversationId
                  messageId:(NSString *)messageId;

- (uint64_t)sendAccountTextMessage:(NSString *)accountId
                    conversationId:(NSString *)conversationId
                          messages:(NSDictionary<NSString *, NSString *> *)messages
                              flag:(int)flag;

- (NSDictionary<NSString *, NSString *> *)getConversationPreferences:(NSString *)accountId
                                                       conversationId:(NSString *)conversationId;

/// What this account may do in a swarm, as daemon permission keys.
- (NSArray<NSString *> *)getConversationPermissions:(NSString *)accountId
                                     conversationId:(NSString *)conversationId;

- (void)setConversationPreferences:(NSString *)accountId
                    conversationId:(NSString *)conversationId
                             prefs:(NSDictionary<NSString *, NSString *> *)prefs;

// Collaborative documents. conversationId is the bare hex id; "swarm:" is rejected silently.
- (NSString *)createCollaborativeDocument:(NSString *)accountId
                           conversationId:(NSString *)conversationId
                                     name:(NSString *)name
                                 mimeType:(NSString *)mimeType;
- (NSData *)openCollaborativeDocument:(NSString *)accountId
                       conversationId:(NSString *)conversationId
                           documentId:(NSString *)documentId;
- (void)closeCollaborativeDocument:(NSString *)accountId
                    conversationId:(NSString *)conversationId
                        documentId:(NSString *)documentId;
- (BOOL)removeCollaborativeDocument:(NSString *)accountId
                     conversationId:(NSString *)conversationId
                         documentId:(NSString *)documentId;
- (BOOL)removeCollaborativeDocumentLocally:(NSString *)accountId
                            conversationId:(NSString *)conversationId
                                documentId:(NSString *)documentId;
- (void)applyCollaborativeUpdate:(NSString *)accountId
                  conversationId:(NSString *)conversationId
                      documentId:(NSString *)documentId
                          update:(NSData *)update;
- (NSData *)collaborativeDocumentState:(NSString *)accountId
                        conversationId:(NSString *)conversationId
                            documentId:(NSString *)documentId;
- (void)setCollaborativeAwareness:(NSString *)accountId
                   conversationId:(NSString *)conversationId
                       documentId:(NSString *)documentId
                            state:(NSString *)state;
- (void)setCollaborativeDocumentName:(NSString *)accountId
                      conversationId:(NSString *)conversationId
                          documentId:(NSString *)documentId
                                name:(NSString *)name;
- (NSString *)collaborativeDocumentName:(NSString *)accountId
                         conversationId:(NSString *)conversationId
                             documentId:(NSString *)documentId;
- (NSArray<NSDictionary<NSString *, NSString *> *> *)getCollaborativeDocuments:(NSString *)accountId
                                                                 conversationId:(NSString *)conversationId;
- (NSArray<NSDictionary<NSString *, NSString *> *> *)getCollaborativeDocumentHistory:(NSString *)accountId
                                                                       conversationId:(NSString *)conversationId
                                                                           documentId:(NSString *)documentId
                                                                                  max:(uint32_t)max;
- (NSData *)collaborativeDocumentStateAt:(NSString *)accountId
                          conversationId:(NSString *)conversationId
                              documentId:(NSString *)documentId
                                commitId:(NSString *)commitId;
- (NSString *)addCollaborativeAttachment:(NSString *)accountId
                          conversationId:(NSString *)conversationId
                              documentId:(NSString *)documentId
                                    data:(NSData *)data;
- (NSData *)collaborativeAttachment:(NSString *)accountId
                     conversationId:(NSString *)conversationId
                         documentId:(NSString *)documentId
                       attachmentId:(NSString *)attachmentId;

// =========================================================================
// Calls (12 methods)
// =========================================================================

- (NSString *)placeCall:(NSString *)accountId uri:(NSString *)uri withVideo:(BOOL)withVideo;

- (void)acceptCall:(NSString *)accountId callId:(NSString *)callId withVideo:(BOOL)withVideo;

- (void)refuseCall:(NSString *)accountId callId:(NSString *)callId;

- (void)hangUp:(NSString *)accountId callId:(NSString *)callId;

- (void)holdCall:(NSString *)accountId callId:(NSString *)callId;

- (void)unholdCall:(NSString *)accountId callId:(NSString *)callId;

- (void)muteAudio:(NSString *)accountId callId:(NSString *)callId muted:(BOOL)muted;

- (void)muteVideo:(NSString *)accountId callId:(NSString *)callId muted:(BOOL)muted;

- (NSDictionary<NSString *, NSString *> *)getCallDetails:(NSString *)accountId
                                                  callId:(NSString *)callId;

// NOTE: despite its name this is libjami::getCallList — the account's call ids. The
// per-conversation libjami::getActiveCalls is getConversationActiveCalls:conversationId: below.
- (NSArray<NSString *> *)getActiveCalls:(NSString *)accountId;

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getConversationActiveCalls:(NSString *)accountId
                                                                conversationId:(NSString *)conversationId;

// Local call recording (libjami::toggleRecording / getIsRecording).
- (BOOL)toggleRecording:(NSString *)accountId callId:(NSString *)callId;
- (BOOL)isRecording:(NSString *)accountId callId:(NSString *)callId;

- (void)sendTextMessage:(NSString *)accountId callId:(NSString *)callId
               messages:(NSDictionary<NSString *, NSString *> *)messages
                   from:(NSString *)from isMixed:(BOOL)isMixed;

- (BOOL)addMainParticipant:(NSString *)accountId conferenceId:(NSString *)conferenceId;

- (BOOL)detachParticipant:(NSString *)accountId callId:(NSString *)callId;

- (BOOL)transfer:(NSString *)accountId callId:(NSString *)callId to:(NSString *)to;

- (BOOL)attendedTransfer:(NSString *)accountId callId:(NSString *)callId targetId:(NSString *)targetId;

- (void)playDtmf:(NSString *)key;

- (void)muteCapture:(BOOL)muted;

- (BOOL)isCaptureMuted;

// Daemon settings & diagnostics
- (NSString *)recordPath;
- (void)setRecordPathValue:(NSString *)path;
- (int32_t)historyLimit;
- (void)setHistoryLimitDays:(int32_t)days;
- (int32_t)ringingTimeout;
- (void)setRingingTimeoutSeconds:(int32_t)seconds;
- (void)monitorDaemon:(BOOL)continuous;
- (NSArray<NSDictionary<NSString *, NSString *> *> *)connectionList:(NSString *)accountId
                                                     conversationId:(NSString *)conversationId;

- (void)muteRingtone:(BOOL)muted;

// Audio processing
- (void)setNoiseSuppression:(BOOL)enabled;
- (void)setEchoCancellation:(BOOL)enabled;
- (NSString *)noiseSuppressState;
- (void)setAgcState:(BOOL)enabled;

// Turns AudioMeter signals on or off for a device id or call id ("" = the default devices).
- (void)setAudioMeterState:(NSString *)audioId state:(BOOL)state;

// Push notifications. These only hand the token/payload to the daemon; end-to-end push
// additionally needs PushKit on the app side and a push proxy server.
- (void)setPushNotificationToken:(NSString *)token;
- (void)setPushNotificationTopic:(NSString *)topic;
- (void)setPushNotificationConfig:(NSDictionary<NSString *, NSString *> *)config;
- (void)pushNotificationReceived:(NSString *)from data:(NSDictionary<NSString *, NSString *> *)data;

- (BOOL)requestMediaChange:(NSString *)accountId
                    callId:(NSString *)callId
                 mediaList:(NSArray<NSDictionary<NSString *, NSString *> *> *)mediaList;

- (BOOL)answerMediaChangeRequest:(NSString *)accountId
                          callId:(NSString *)callId
                       mediaList:(NSArray<NSDictionary<NSString *, NSString *> *> *)mediaList;

- (void)switchCamera;

- (void)switchAudioOutputUseSpeaker:(BOOL)useSpeaker;

// =========================================================================
// Conference Calls (10 methods)
// =========================================================================

- (NSString *)createConference:(NSString *)accountId
               participantUris:(NSArray<NSString *> *)participantUris;

- (void)joinParticipant:(NSString *)accountId
                 callId:(NSString *)callId
              accountId2:(NSString *)accountId2
                 callId2:(NSString *)callId2;

- (void)addParticipantToConference:(NSString *)accountId
                            callId:(NSString *)callId
               conferenceAccountId:(NSString *)conferenceAccountId
                      conferenceId:(NSString *)conferenceId;

// Each entry is "<peer uri>,<account id>", as libjami::createConfFromParticipantList expects.
- (void)createConfFromParticipantList:(NSString *)accountId
                         participants:(NSArray<NSString *> *)participants;

- (void)hangUpConference:(NSString *)accountId conferenceId:(NSString *)conferenceId;

- (NSDictionary<NSString *, NSString *> *)getConferenceDetails:(NSString *)accountId
                                                  conferenceId:(NSString *)conferenceId;

- (NSArray<NSString *> *)getConferenceParticipants:(NSString *)accountId
                                      conferenceId:(NSString *)conferenceId;

- (NSArray<NSDictionary<NSString *, NSString *> *> *)getConferenceInfos:(NSString *)accountId
                                                           conferenceId:(NSString *)conferenceId;

- (void)setConferenceLayout:(NSString *)accountId
               conferenceId:(NSString *)conferenceId
                     layout:(JBConferenceLayout)layout;

- (void)muteConferenceParticipant:(NSString *)accountId
                     conferenceId:(NSString *)conferenceId
                   participantUri:(NSString *)participantUri
                            muted:(BOOL)muted;

- (void)hangUpConferenceParticipant:(NSString *)accountId
                       conferenceId:(NSString *)conferenceId
                     participantUri:(NSString *)participantUri
                           deviceId:(NSString *)deviceId;

- (void)muteParticipantStream:(NSString *)accountId
                 conferenceId:(NSString *)conferenceId
               participantUri:(NSString *)participantUri
                     deviceId:(NSString *)deviceId
                     streamId:(NSString *)streamId
                        muted:(BOOL)muted;

- (void)setActiveParticipantStream:(NSString *)accountId
                      conferenceId:(NSString *)conferenceId
                    participantUri:(NSString *)participantUri
                          deviceId:(NSString *)deviceId
                          streamId:(NSString *)streamId
                            active:(BOOL)active;

- (void)raiseParticipantHand:(NSString *)accountId
                conferenceId:(NSString *)conferenceId
              participantUri:(NSString *)participantUri
                    deviceId:(NSString *)deviceId
                     raised:(BOOL)raised;

- (void)setParticipantModerator:(NSString *)accountId
                   conferenceId:(NSString *)conferenceId
                 participantUri:(NSString *)participantUri
                      moderator:(BOOL)moderator;

- (BOOL)holdConference:(NSString *)accountId conferenceId:(NSString *)conferenceId;
- (BOOL)unholdConference:(NSString *)accountId conferenceId:(NSString *)conferenceId;
- (BOOL)resumeConference:(NSString *)accountId conferenceId:(NSString *)conferenceId;
- (void)setActiveParticipant:(NSString *)accountId conferenceId:(NSString *)conferenceId callId:(NSString *)callId;

// =========================================================================
// File Transfer (4 methods)
// =========================================================================

// libjami::sendFile. `parent` is the id of the message being replied to, or "".
- (void)sendFile:(NSString *)accountId
  conversationId:(NSString *)conversationId
        filePath:(NSString *)filePath
     displayName:(NSString *)displayName
          parent:(NSString *)parent;

- (void)acceptFileTransfer:(NSString *)accountId
            conversationId:(NSString *)conversationId
             interactionId:(NSString *)interactionId
                    fileId:(NSString *)fileId
           destinationPath:(NSString *)destinationPath;

- (void)cancelFileTransfer:(NSString *)accountId
            conversationId:(NSString *)conversationId
                    fileId:(NSString *)fileId;

- (nullable JBFileTransferInfo *)getFileTransferInfo:(NSString *)accountId
                                      conversationId:(NSString *)conversationId
                                              fileId:(NSString *)fileId;

// =========================================================================
// Video (5 methods)
// =========================================================================

- (NSArray<NSString *> *)getVideoDevices;
- (NSString *)getCurrentVideoDevice;
- (void)setVideoDevice:(NSString *)deviceId;
- (void)startVideo;
- (void)stopVideo;

- (void)setDefaultVideoDevice:(NSString *)deviceId;
- (void)setDeviceOrientation:(NSString *)deviceId angle:(int)angle;
- (void)applyVideoSettings:(NSString *)deviceId settings:(NSDictionary<NSString *, NSString *> *)settings;
- (BOOL)switchVideoInput:(NSString *)accountId callId:(NSString *)callId uri:(NSString *)uri;
- (void)addVideoDevice:(NSString *)node;
- (void)removeVideoDevice:(NSString *)node;

/// Registers a capture device with the capabilities the daemon needs to open it.
/// The daemon ignores a device registered without at least one
/// format/width/height/rate entry, which is what `addVideoDevice:` sends.
- (void)addVideoDevice:(NSString *)node width:(int)width height:(int)height rate:(int)rate;

// -------------------------------------------------------------------------
// Video frames (iOS only; no-ops elsewhere)
//
// Ported from jami-client-ios VideoAdapter.mm / VideoUtils.mm.
// See doc/ios-video-pipeline.md.
// -------------------------------------------------------------------------

/// Hands one captured camera frame to the daemon's encoder without copying it.
/// `videoInputId` is the input URI the daemon captures from ("camera://<device>");
/// if the daemon has no such input open, the frame is dropped.
/// `angle` is the rotation, in degrees, the receiver must apply to show it upright.
- (void)writeOutgoingFrame:(CVImageBufferRef)image
                     angle:(int)angle
              videoInputId:(NSString *)videoInputId;

/// Starts receiving decoded frames for `sinkId` (a stream announced by
/// `onDecodingStarted:`). Frames are rendered into the layer attached with
/// `attachDisplayLayer:toSink:`. Returns NO if the daemon has no such sink.
- (BOOL)registerSinkTarget:(NSString *)sinkId width:(int)width height:(int)height;

/// Stops frame delivery for `sinkId`. Once this returns no frame for it is in flight.
- (void)removeSinkTarget:(NSString *)sinkId;

/// Renders `sinkId`'s frames into `layer`. Passing nil detaches it; frames then
/// keep arriving but are dropped.
- (void)attachDisplayLayer:(nullable AVSampleBufferDisplayLayer *)layer toSink:(NSString *)sinkId;

/// macOS: the newest decoded frame of `sinkId` as a 32BGRA pixel buffer, if one
/// arrived after `sequence` (0 for "any"); NULL otherwise. +1 retained: the caller
/// releases it. `outSequence` gets the newest frame's number, `outRotation` the
/// rotation in degrees it should be shown at. Frames are kept only for sinks
/// registered with registerSinkTarget:. Always NULL on iOS, which renders into a
/// display layer instead.
- (nullable CVPixelBufferRef)copyFrameForSink:(NSString *)sinkId
                                     newerThan:(int64_t)sequence
                                      sequence:(int64_t *)outSequence
                                      rotation:(int *)outRotation CF_RETURNS_RETAINED;

/// Width and height of the last frame received for `sinkId`, or {0, 0}.
- (CGSize)renderSizeForSink:(NSString *)sinkId;

/// Sizes `layer` to its superlayer and turns it by the rotation of the last frame
/// rendered into it. Call from the container view's layout pass instead of setting
/// the layer's frame (a frame is undefined on a rotated layer). Main thread only.
+ (void)layoutDisplayLayer:(AVSampleBufferDisplayLayer *)layer;

// =========================================================================
// Audio Settings (4 methods)
// =========================================================================

- (NSArray<NSString *> *)getAudioOutputDevices;
- (NSArray<NSString *> *)getAudioInputDevices;
- (void)setAudioOutputDevice:(int)index;
- (void)setAudioInputDevice:(int)index;

// =========================================================================
// Codec Management
// =========================================================================

- (NSArray<NSNumber *> *)getCodecList;
- (NSArray<NSNumber *> *)getActiveCodecList:(NSString *)accountId;
- (void)setActiveCodecList:(NSString *)accountId codecList:(NSArray<NSNumber *> *)codecList;
- (NSDictionary<NSString *, NSString *> *)getCodecDetails:(NSString *)accountId codecId:(uint32_t)codecId;

// =========================================================================
// Extensions (libjami plugin_manager_interface.h)
// =========================================================================
// Present in every daemon build; without plugin support they return empty values.

- (BOOL)getPluginsEnabled;
- (void)setPluginsEnabled:(BOOL)enabled;
- (NSArray<NSString *> *)getInstalledPlugins;
- (NSArray<NSString *> *)getLoadedPlugins;
- (BOOL)loadPlugin:(NSString *)path;
- (BOOL)unloadPlugin:(NSString *)path;
- (NSDictionary<NSString *, NSString *> *)getPluginDetails:(NSString *)path;
- (NSArray<NSDictionary<NSString *, NSString *> *> *)getPluginPreferences:(NSString *)path accountId:(NSString *)accountId;
- (NSDictionary<NSString *, NSString *> *)getPluginPreferencesValues:(NSString *)path accountId:(NSString *)accountId;
- (BOOL)setPluginPreference:(NSString *)path accountId:(NSString *)accountId key:(NSString *)key value:(NSString *)value;
- (BOOL)resetPluginPreferencesValues:(NSString *)path accountId:(NSString *)accountId;
- (int32_t)installPlugin:(NSString *)jplPath force:(BOOL)force;
- (int32_t)uninstallPlugin:(NSString *)path;
- (NSArray<NSString *> *)getChatHandlers;
- (NSDictionary<NSString *, NSString *> *)getChatHandlerDetails:(NSString *)handlerId;
- (NSArray<NSString *> *)getChatHandlerStatus:(NSString *)accountId peerId:(NSString *)peerId;
- (void)toggleChatHandler:(NSString *)handlerId accountId:(NSString *)accountId peerId:(NSString *)peerId enabled:(BOOL)enabled;

// =========================================================================
// Conversation History (2 methods)
// =========================================================================

- (uint32_t)countInteractions:(NSString *)accountId
               conversationId:(NSString *)conversationId
                         toId:(NSString *)toId
                       fromId:(NSString *)fromId
                    authorUri:(NSString *)authorUri;

- (void)clearCache:(NSString *)accountId conversationId:(NSString *)conversationId;

// =========================================================================
// Certificate Management (9 methods)
// =========================================================================

- (NSArray<NSString *> *)getPinnedCertificates:(NSString *)accountId;

- (NSArray<NSString *> *)getCertificatesByStatus:(NSString *)accountId
                                          status:(NSString *)status;

- (NSDictionary<NSString *, NSString *> *)getCertificateDetails:(NSString *)accountId
                                                         certId:(NSString *)certId;

- (NSDictionary<NSString *, NSString *> *)validateCertificate:(NSString *)accountId
                                                       certId:(NSString *)certId;

- (NSArray<NSString *> *)pinCertificate:(NSString *)accountId
                            certificate:(NSData *)certificate
                                  local:(BOOL)local;

- (void)pinCertificatePath:(NSString *)accountId path:(NSString *)path;

- (BOOL)unpinCertificate:(NSString *)accountId certId:(NSString *)certId;

- (uint32_t)unpinCertificatePath:(NSString *)accountId path:(NSString *)path;

- (BOOL)setCertificateStatus:(NSString *)accountId
                      certId:(NSString *)certId
                      status:(NSString *)status;

// =========================================================================
// File Picker (1 method)
// =========================================================================

/**
 * Presents a UIDocumentPickerViewController from the topmost view controller.
 * Copies the selected file to the app's tmp directory and invokes the completion
 * block with its absolute path, or nil if the user cancels.
 * Must be called from the main thread.
 */
- (void)presentDocumentPickerWithMimeTypes:(NSArray<NSString *> *)mimeTypes
                                completion:(void (^)(NSString * _Nullable filePath))completion;

/**
 * Presents the device camera and delivers the captured photo as a JPEG file path.
 * Calls completion with the temp file path, or nil if the user cancels or camera is unavailable.
 * Must be called from the main thread.
 */
- (void)presentImageCapture:(void (^)(NSString * _Nullable filePath))completion;

- (NSString *)captureRecentLogs:(int)maxLines;

/// Empties the log: truncates the current native log file (on its write queue, so no line is
/// half-written), deletes the older ones and the saved crash report (jami_last_crash.txt).
/// Blocks until done.
- (void)clearLogs;

@end

NS_ASSUME_NONNULL_END
