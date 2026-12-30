package io.tezos.octezconnect.blockchain.tezos.internal.message.v3

import io.mockk.MockKAnnotations
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.tezos.octezconnect.blockchain.tezos.Tezos
import io.tezos.octezconnect.blockchain.tezos.data.TezosAccount
import io.tezos.octezconnect.blockchain.tezos.data.TezosAppMetadata
import io.tezos.octezconnect.blockchain.tezos.data.TezosNetwork
import io.tezos.octezconnect.blockchain.tezos.data.TezosNotification
import io.tezos.octezconnect.blockchain.tezos.data.TezosPermission
import io.tezos.octezconnect.blockchain.tezos.data.TezosThreshold
import io.tezos.octezconnect.blockchain.tezos.data.operation.TezosEndorsementOperation
import io.tezos.octezconnect.blockchain.tezos.data.operation.TezosOperation
import io.tezos.octezconnect.blockchain.tezos.internal.creator.*
import io.tezos.octezconnect.blockchain.tezos.internal.serializer.*
import io.tezos.octezconnect.blockchain.tezos.internal.wallet.TezosWallet
import io.tezos.octezconnect.blockchain.tezos.message.request.BroadcastTezosRequest
import io.tezos.octezconnect.blockchain.tezos.message.request.OperationTezosRequest
import io.tezos.octezconnect.blockchain.tezos.message.request.PermissionTezosRequest
import io.tezos.octezconnect.blockchain.tezos.message.request.SignPayloadTezosRequest
import io.tezos.octezconnect.blockchain.tezos.message.response.BroadcastTezosResponse
import io.tezos.octezconnect.blockchain.tezos.message.response.OperationTezosResponse
import io.tezos.octezconnect.blockchain.tezos.message.response.PermissionTezosResponse
import io.tezos.octezconnect.blockchain.tezos.message.response.SignPayloadTezosResponse
import io.tezos.octezconnect.core.data.Connection
import io.tezos.octezconnect.core.data.SigningType
import io.tezos.octezconnect.core.internal.BeaconConfiguration
import io.tezos.octezconnect.core.internal.compat.CoreCompat
import io.tezos.octezconnect.core.internal.di.DependencyRegistry
import io.tezos.octezconnect.core.internal.message.v3.*
import io.tezos.octezconnect.core.internal.serializer.coreJson
import io.tezos.octezconnect.core.internal.storage.MockSecureStorage
import io.tezos.octezconnect.core.internal.storage.MockStorage
import io.tezos.octezconnect.core.internal.storage.StorageManager
import io.tezos.octezconnect.core.internal.utils.IdentifierCreator
import io.tezos.octezconnect.core.message.*
import io.tezos.octezconnect.core.scope.BeaconScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import mockDependencyRegistry
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals

internal class V3TezosMessageTest {
    @MockK
    private lateinit var wallet: TezosWallet

    @MockK
    private lateinit var identifierCreator: IdentifierCreator

    private lateinit var dependencyRegistry: DependencyRegistry
    private lateinit var storageManager: StorageManager

    private lateinit var json: Json

    private val beaconScope: BeaconScope = BeaconScope.Global

    @Before
    fun setup() {
        MockKAnnotations.init(this)

        storageManager = StorageManager(beaconScope, MockStorage(), MockSecureStorage(), identifierCreator, BeaconConfiguration(ignoreUnsupportedBlockchains = false))
        val tezos = Tezos(
            wallet,
            TezosCreator(
                DataTezosCreator(storageManager, identifierCreator),
                V1BeaconMessageTezosCreator(),
                V2BeaconMessageTezosCreator(),
                V3BeaconMessageTezosCreator(),
            ),
            TezosSerializer(
                DataTezosSerializer(),
                V1BeaconMessageTezosSerializer(),
                V2BeaconMessageTezosSerializer(),
                V3BeaconMessageTezosSerializer(),
            ),
        )

        dependencyRegistry = mockDependencyRegistry(tezos)
        every { dependencyRegistry.storageManager } returns storageManager
        every { dependencyRegistry.identifierCreator } returns identifierCreator

        json = coreJson(dependencyRegistry.blockchainRegistry, CoreCompat(beaconScope))
    }

    @Test
    fun `is deserialized from JSON`() {
        messagesWithJsonStrings()
            .map { json.decodeFromString<V3BeaconMessage>(it.second) to it.first }
            .forEach {
                assertEquals(it.second, it.first)
            }
    }

    @Test
    fun `serializes to JSON`() {
        messagesWithJsonStrings()
            .map { json.decodeFromString(JsonObject.serializer(), json.encodeToString(it.first)) to
                    json.decodeFromString(JsonObject.serializer(), it.second) }
            .forEach {
                assertEquals(it.second, it.first)
            }
    }

    @Test
    fun `decodes permission response without optional fields and still encodes them as null`() {
        val network: TezosNetwork = TezosNetwork.Custom()
        val jsonString = """
            {
                "id": "id",
                "version": "3",
                "senderId": "senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "permission_response",
                    "blockchainData": {
                        "accountId": "accountId",
                        "publicKey": "publicKey",
                        "address": "address",
                        "network": ${json.encodeToString(network)},
                        "scopes": []
                    }
                }
            }
        """.trimIndent()
        val expected = V3BeaconMessage(
            "id",
            "3",
            "senderId",
            PermissionV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                PermissionV3TezosResponse("accountId", "publicKey", "address", network, emptyList(), null, null, null),
            ),
        )

        val decoded = json.decodeFromString<V3BeaconMessage>(jsonString)
        val encoded = json.decodeFromString(JsonObject.serializer(), json.encodeToString(expected))
        val blockchainData = (encoded["message"] as JsonObject)["blockchainData"] as JsonObject

        assertEquals(expected, decoded)
        listOf("appMetadata", "threshold", "notification").forEach { assertEquals(JsonNull, blockchainData[it]) }
    }

    @Test
    fun `is created from Beacon message`() {
        val version = "3"
        val senderId = "senderId"

        versionedWithBeacon(version, senderId)
            .map { V3BeaconMessage.from(senderId, it.second, V3BeaconMessage.Context(dependencyRegistry.blockchainRegistry)) to it.first }
            .forEach {
                assertEquals(it.second, it.first)
            }
    }

    @Test
    fun `converts to Beacon message`() {
        val senderId = "senderId"
        val otherId = "otherId"
        val origin = Connection.Id.P2P(senderId)
        val destination = Connection.Id.P2P("receiverId")

        val matchingAppMetadata = TezosAppMetadata(senderId, "v3App")
        val otherAppMetadata = TezosAppMetadata(otherId, "v3OtherApp")

        runBlocking { storageManager.setAppMetadata(listOf(otherAppMetadata, matchingAppMetadata)) }

        runBlocking {
            versionedWithBeacon(senderId = senderId, appMetadata = matchingAppMetadata, origin = origin, destination = destination)
                .map { it.first.toBeaconMessage(origin, destination, beaconScope) to it.second }
                .forEach {
                    assertEquals(it.second, it.first)
                }
        }
    }

    // -- message to JSON --

    private fun messagesWithJsonStrings() =
        listOf(
            createPermissionRequestJsonPair(),
            createPermissionRequestJsonPair(scopes = listOf(TezosPermission.Scope.Sign)),
            createOperationRequestJsonPair(),
            createOperationRequestJsonPair(tezosOperations = listOf(TezosEndorsementOperation("level"))),
            createSignPayloadRequestJsonPair(),
            createBroadcastRequestJsonPair(),

            createPermissionResponseJsonPair(),
            createOperationResponseJsonPair(),
            createSignPayloadResponseJsonPair(),
            createBroadcastResponseJsonPair(),
        )

    // -- V2BeaconMessage to BeaconMessage --

    private fun versionedWithBeacon(
        version: String = "3",
        senderId: String = "senderId",
        origin: Connection.Id = Connection.Id.P2P(senderId),
        destination: Connection.Id = Connection.Id.P2P("receiverId"),
        appMetadata: TezosAppMetadata? = null,
    ): List<Pair<V3BeaconMessage, BeaconMessage>> =
        listOf(
            createPermissionRequestPair(version = version, senderId = senderId, origin = origin, destination = destination),
            createOperationRequestPair(version = version, senderId = senderId, appMetadata = appMetadata, origin = origin, destination = destination),
            createOperationRequestPair(
                version = version,
                senderId = senderId,
                tezosOperations = listOf(TezosEndorsementOperation("level")),
                appMetadata = appMetadata,
                origin = origin,
                destination = destination,
            ),
            createSignPayloadRequestPair(version = version, senderId = senderId, appMetadata = appMetadata, origin = origin, destination = destination),
            createBroadcastRequestPair(version = version, senderId = senderId, appMetadata = appMetadata, origin = origin, destination = destination),

            createPermissionResponsePair(version = version, senderId = senderId, destination = destination),
            createOperationResponsePair(version = version, senderId = senderId, destination = destination),
            createSignPayloadResponsePair(version = version, senderId = senderId, destination = destination),
            createBroadcastResponsePair(version = version, senderId = senderId, destination = destination),
        )

    // -- request to JSON --

    private fun createPermissionRequestJsonPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        appMetadata: V3TezosAppMetadata = V3TezosAppMetadata(senderId, "v3App"),
        network: TezosNetwork = TezosNetwork.Custom(),
        scopes: List<TezosPermission.Scope> = emptyList()
    ): Pair<V3BeaconMessage, String> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            PermissionV3BeaconRequestContent(
                Tezos.IDENTIFIER,
                PermissionV3TezosRequest(
                    network,
                    appMetadata,
                    scopes,
                ),
            ),
        ) to """
            {
                "id": "$id",
                "version": "$version",
                "senderId": "$senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "permission_request",
                    "blockchainData": {
                        "appMetadata": ${json.encodeToString(appMetadata)},
                        "network": ${json.encodeToString(network)},
                        "scopes": ${json.encodeToString(scopes)}
                    }
                }
            }
        """.trimIndent()

    private fun createOperationRequestJsonPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        accountId: String = "accountId",
        network: TezosNetwork = TezosNetwork.Custom(),
        tezosOperations: List<TezosOperation> = emptyList(),
        sourceAddress: String = "sourceAddress"
    ): Pair<V3BeaconMessage, String> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconRequestContent(
                Tezos.IDENTIFIER,
                accountId,
                OperationV3TezosRequest(
                    network,
                    tezosOperations,
                    sourceAddress,
                ),
            ),
        ) to """
            {
                "id": "$id",
                "version": "$version",
                "senderId": "$senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "blockchain_request",
                    "accountId": "$accountId",
                    "blockchainData": {
                        "type": "operation_request",
                        "network": ${json.encodeToString(network)},
                        "operationDetails": ${json.encodeToString(tezosOperations)},
                        "sourceAddress": "$sourceAddress"
                    }
                }
            }
        """.trimIndent()

    private fun createSignPayloadRequestJsonPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        accountId: String = "accountId",
        signingType: SigningType = SigningType.Raw,
        payload: String = "payload",
        sourceAddress: String = "sourceAddress",
    ): Pair<V3BeaconMessage, String> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconRequestContent(
                Tezos.IDENTIFIER,
                accountId,
                SignPayloadV3TezosRequest(
                    signingType,
                    payload,
                    sourceAddress,
                ),
            ),
        ) to """
            {
                "id": "$id",
                "version": "$version",
                "senderId": "$senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "blockchain_request",
                    "accountId": "$accountId",
                    "blockchainData": {
                        "type": "sign_payload_request",
                        "signingType": ${json.encodeToString(signingType)},
                        "payload": "$payload",
                        "sourceAddress": "$sourceAddress"
                    }
                }
            }
        """.trimIndent()


    private fun createBroadcastRequestJsonPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        accountId: String = "accountId",
        network: TezosNetwork = TezosNetwork.Custom(),
        signedTransaction: String = "signedTransaction"
    ): Pair<V3BeaconMessage, String> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconRequestContent(
                Tezos.IDENTIFIER,
                accountId,
                BroadcastV3TezosRequest(
                    network,
                    signedTransaction,
                ),
            ),
        ) to """
            {
                "id": "$id",
                "version": "$version",
                "senderId": "$senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "blockchain_request",
                    "accountId": "$accountId",
                    "blockchainData": {
                        "type": "broadcast_request",
                        "network": ${json.encodeToString(network)},
                        "signedTransaction": "$signedTransaction"
                    }
                }
            }
        """.trimIndent()

    // -- response to JSON --

    private fun createPermissionResponseJsonPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        accountId: String = "accountId",
        publicKey: String = "publicKey",
        address: String = "address",
        network: TezosNetwork = TezosNetwork.Custom(),
        scopes: List<TezosPermission.Scope> = emptyList(),
        appMetadata: V3TezosAppMetadata = V3TezosAppMetadata("id", "name", "icon"),
        threshold: TezosThreshold = TezosThreshold("123", "1"),
        notification: TezosNotification = TezosNotification(1, "url", "test")
    ): Pair<V3BeaconMessage, String> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            PermissionV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                PermissionV3TezosResponse(
                    accountId,
                    publicKey,
                    address,
                    network,
                    scopes,
                    appMetadata,
                    threshold,
                    notification
                ),
            ),
        ) to """
            {
                "id": "$id",
                "version": "$version",
                "senderId": "$senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "permission_response",
                    "blockchainData": {
                        "accountId": "$accountId",
                        "publicKey": "$publicKey",
                        "address": "$address",
                        "network": ${json.encodeToString(network)},
                        "appMetadata": ${json.encodeToString(appMetadata)},
                        "scopes": ${json.encodeToString(scopes)},
                        "threshold": ${json.encodeToString(threshold)},
                        "notification": ${json.encodeToString(notification)}
                    }
                }
            }
        """.trimIndent()

    private fun createOperationResponseJsonPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        transactionHash: String = "transactionHash"
    ): Pair<V3BeaconMessage, String> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                OperationV3TezosResponse(transactionHash),
            ),
        ) to """
            {
                "id": "$id",
                "version": "$version",
                "senderId": "$senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "blockchain_response",
                    "blockchainData": {
                        "type": "operation_response",
                        "transactionHash": "$transactionHash"
                    }
                }
            }
        """.trimIndent()

    private fun createSignPayloadResponseJsonPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        signingType: SigningType = SigningType.Raw,
        signature: String = "signature",
    ): Pair<V3BeaconMessage, String> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                SignPayloadV3TezosResponse(
                    signingType,
                    signature
                ),
            ),
        ) to """
            {
                "id": "$id",
                "version": "$version",
                "senderId": "$senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "blockchain_response",
                    "blockchainData": {
                        "type": "sign_payload_response",
                        "signingType": ${json.encodeToString(signingType)},
                        "signature": "$signature"
                    }
                }
            }
        """.trimIndent()

    private fun createBroadcastResponseJsonPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        transactionHash: String = "transactionHash"
    ): Pair<V3BeaconMessage, String> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                BroadcastV3TezosResponse(transactionHash),
            ),
        ) to """
            {
                "id": "$id",
                "version": "$version",
                "senderId": "$senderId",
                "message": {
                    "blockchainIdentifier": "${Tezos.IDENTIFIER}",
                    "type": "blockchain_response",
                    "blockchainData": {
                        "type": "broadcast_response",
                        "transactionHash": "$transactionHash"   
                    }
                }
            }
        """.trimIndent()

    // -- request to BeaconMessage --

    private fun createPermissionRequestPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        appMetadata: V3TezosAppMetadata = V3TezosAppMetadata("senderId", "v2App"),
        network: TezosNetwork = TezosNetwork.Custom(),
        scopes: List<TezosPermission.Scope> = emptyList(),
        origin: Connection.Id = Connection.Id.P2P(senderId),
        destination: Connection.Id? = Connection.Id.P2P("receiverId"),
    ): Pair<V3BeaconMessage, PermissionBeaconRequest> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            PermissionV3BeaconRequestContent(
                Tezos.IDENTIFIER,
                PermissionV3TezosRequest(
                    network,
                    appMetadata,
                    scopes,
                ),
            ),
        ) to PermissionTezosRequest(id, version, Tezos.IDENTIFIER, senderId, appMetadata.toAppMetadata(), origin, destination, network, scopes)

    private fun createOperationRequestPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        accountId: String = "accountId",
        network: TezosNetwork = TezosNetwork.Custom(),
        tezosOperations: List<TezosOperation> = emptyList(),
        sourceAddress: String = "sourceAddress",
        appMetadata: TezosAppMetadata? = null,
        origin: Connection.Id = Connection.Id.P2P(senderId),
        destination: Connection.Id? = Connection.Id.P2P("receiverId"),
    ): Pair<V3BeaconMessage, BlockchainBeaconRequest> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconRequestContent(
                Tezos.IDENTIFIER,
                accountId,
                OperationV3TezosRequest(
                    network,
                    tezosOperations,
                    sourceAddress,
                ),
            ),
        ) to OperationTezosRequest(id, version, Tezos.IDENTIFIER, senderId, appMetadata, origin, destination, accountId, network, tezosOperations, sourceAddress)

    private fun createSignPayloadRequestPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        accountId: String = "accountId",
        signingType: SigningType = SigningType.Raw,
        payload: String = "payload",
        sourceAddress: String = "sourceAddress",
        appMetadata: TezosAppMetadata? = null,
        origin: Connection.Id = Connection.Id.P2P(senderId),
        destination: Connection.Id? = Connection.Id.P2P("receiverId"),
    ): Pair<V3BeaconMessage, BlockchainBeaconRequest> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconRequestContent(
                Tezos.IDENTIFIER,
                accountId,
                SignPayloadV3TezosRequest(
                    signingType,
                    payload,
                    sourceAddress,
                ),
            ),
        ) to SignPayloadTezosRequest(id, version, Tezos.IDENTIFIER, senderId, appMetadata, origin, destination, accountId, signingType, payload, sourceAddress)

    private fun createBroadcastRequestPair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        accountId: String = "accountId",
        network: TezosNetwork = TezosNetwork.Custom(),
        signedTransaction: String = "signedTransaction",
        appMetadata: TezosAppMetadata? = null,
        origin: Connection.Id = Connection.Id.P2P(senderId),
        destination: Connection.Id? = Connection.Id.P2P("receiverId"),
    ): Pair<V3BeaconMessage, BlockchainBeaconRequest> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconRequestContent(
                Tezos.IDENTIFIER,
                accountId,
                BroadcastV3TezosRequest(
                    network,
                    signedTransaction,
                ),
            ),
        ) to BroadcastTezosRequest(id, version, Tezos.IDENTIFIER, senderId, appMetadata, origin, destination, accountId, network, signedTransaction)

    // -- response to BeaconMessage --

    private fun createPermissionResponsePair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        account: TezosAccount = TezosAccount("accountId", TezosNetwork.Custom(), "publicKey", "address"),
        scopes: List<TezosPermission.Scope> = emptyList(),
        appMetadata: TezosAppMetadata = TezosAppMetadata("id", "name", "icon"),
        destination: Connection.Id = Connection.Id.P2P("receiverId"),
        threshold: TezosThreshold = TezosThreshold("123", "1"),
        notification: TezosNotification = TezosNotification(1, "url", "test")
    ): Pair<V3BeaconMessage, PermissionBeaconResponse> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            PermissionV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                PermissionV3TezosResponse(
                    account.accountId,
                    account.publicKey,
                    account.address,
                    account.network,
                    scopes,
                    V3TezosAppMetadata.fromAppMetadata(appMetadata),
                    threshold,
                    notification
                ),
            ),
        ) to PermissionTezosResponse(id, version, destination, Tezos.IDENTIFIER, account, scopes, appMetadata, threshold, notification)

    private fun createOperationResponsePair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        transactionHash: String = "transactionHash",
        destination: Connection.Id = Connection.Id.P2P("receiverId"),
    ): Pair<V3BeaconMessage, BlockchainBeaconResponse> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                OperationV3TezosResponse(transactionHash),
            ),
        ) to OperationTezosResponse(id, version, destination, Tezos.Companion.IDENTIFIER, transactionHash)

    private fun createSignPayloadResponsePair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        signingType: SigningType = SigningType.Raw,
        signature: String = "signature",
        destination: Connection.Id = Connection.Id.P2P("receiverId"),
    ): Pair<V3BeaconMessage, BlockchainBeaconResponse> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                SignPayloadV3TezosResponse(
                    signingType,
                    signature
                ),
            ),
        ) to SignPayloadTezosResponse(id, version, destination, Tezos.Companion.IDENTIFIER, signingType, signature)

    private fun createBroadcastResponsePair(
        version: String = "3",
        id: String = "id",
        senderId: String = "senderId",
        transactionHash: String = "transactionHash",
        destination: Connection.Id = Connection.Id.P2P("receiverId"),
    ): Pair<V3BeaconMessage, BlockchainBeaconResponse> =
        V3BeaconMessage(
            id,
            version,
            senderId,
            BlockchainV3BeaconResponseContent(
                Tezos.IDENTIFIER,
                BroadcastV3TezosResponse(transactionHash),
            ),
        ) to BroadcastTezosResponse(id, version, destination, Tezos.IDENTIFIER, transactionHash)

}