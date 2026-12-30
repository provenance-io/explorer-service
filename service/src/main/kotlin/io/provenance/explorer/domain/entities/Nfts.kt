package io.provenance.explorer.domain.entities

import io.provenance.explorer.OBJECT_MAPPER
import io.provenance.explorer.domain.core.sql.jsonb
import io.provenance.explorer.domain.extensions.execAndMap
import io.provenance.explorer.domain.models.explorer.NftVOTransferObj
import io.provenance.explorer.domain.models.explorer.toNftData
import io.provenance.metadata.v1.Scope
import org.jetbrains.exposed.dao.IntEntity
import org.jetbrains.exposed.dao.IntEntityClass
import org.jetbrains.exposed.dao.id.EntityID
import org.jetbrains.exposed.dao.id.IntIdTable
import org.jetbrains.exposed.sql.ColumnType
import org.jetbrains.exposed.sql.IntegerColumnType
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.TextColumnType
import org.jetbrains.exposed.sql.VarCharColumnType
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.insertAndGetId
import org.jetbrains.exposed.sql.or
import org.jetbrains.exposed.sql.transactions.transaction

object NftScopeTable : IntIdTable(name = "nft_scope") {
    val uuid = varchar("uuid", 128)
    val address = varchar("address", 128)
    val deleted = bool("deleted").default(false)
    val scope = jsonb<NftScopeTable, Scope>("scope", OBJECT_MAPPER).nullable()
}

class NftScopeRecord(id: EntityID<Int>) : IntEntity(id) {
    companion object : IntEntityClass<NftScopeRecord>(NftScopeTable) {

        fun findByUuid(uuid: String) = transaction {
            NftScopeRecord.find { NftScopeTable.uuid eq uuid }.firstOrNull()
        }

        fun findByAddr(addr: String) = transaction {
            NftScopeRecord.find { NftScopeTable.address eq addr }.firstOrNull()
        }

        fun findByScopeId(scopeId: String) = transaction {
            NftScopeRecord.find {
                (NftScopeTable.uuid eq scopeId) or (NftScopeTable.address eq scopeId)
            }.firstOrNull()
        }

        // returns scopes that have the given address as the value owner or one of the owners
        fun findAllByOwner(
            address: String,
            limit: Int? = null,
            offset: Int? = null
        ) = transaction {
            var query = """
                SELECT * FROM nft_scope
                WHERE scope ->> 'value_owner_address' = ?
                OR scope->'owners' @> ?::jsonb
                ORDER BY id DESC
            """.trimIndent()
            val arguments = mutableListOf<Pair<ColumnType, *>>(
                Pair(TextColumnType(), address),
                Pair(TextColumnType(), nftOwnersJson(address))
            )

            limit?.let {
                query += " LIMIT ?"
                arguments.add(Pair(IntegerColumnType(), it))
            }
            offset?.let {
                query += " OFFSET ?"
                arguments.add(Pair(IntegerColumnType(), it))
            }

            query.execAndMap(arguments) { it.toNftData() }
        }

        fun findByValueOwner(address: String, limit: Int? = null, offset: Int? = null) = transaction {
            var query = """
                SELECT * FROM nft_scope
                WHERE scope ->> 'value_owner_address' = ?
                ORDER BY id DESC
            """.trimIndent()
            val arguments = mutableListOf<Pair<ColumnType, *>>(
                Pair(TextColumnType(), address)
            )

            limit?.let {
                query += " LIMIT ?"
                arguments.add(Pair(IntegerColumnType(), it))
            }
            offset?.let {
                query += " OFFSET ?"
                arguments.add(Pair(IntegerColumnType(), it))
            }

            query.execAndMap(arguments) { it.toNftData() }
        }

        fun findByOwnerAndType(address: String, partyType: String, limit: Int? = null, offset: Int? = null) = transaction {
            var query = """
                SELECT * FROM nft_scope
                WHERE scope->'owners' @> ?::jsonb
                ORDER BY id DESC
            """.trimIndent()
            val arguments = mutableListOf<Pair<ColumnType, *>>(
                Pair(TextColumnType(), nftOwnersJson(address, partyType))
            )

            limit?.let {
                query += " LIMIT ?"
                arguments.add(Pair(IntegerColumnType(), it))
            }
            offset?.let {
                query += " OFFSET ?"
                arguments.add(Pair(IntegerColumnType(), it))
            }

            query.execAndMap(arguments) { it.toNftData() }
        }

        // Serialized server-side, then bound as ?::jsonb: Jackson escaping keeps quotes/backslashes
        // in the address from changing the JSON structure, and binding keeps the text out of the SQL.
        internal fun nftOwnersJson(address: String, partyType: String? = null): String =
            OBJECT_MAPPER.writeValueAsString(
                listOf(
                    if (partyType == null) {
                        mapOf("address" to address)
                    } else {
                        mapOf("role" to partyType, "address" to address)
                    }
                )
            )

        /**
         * Rows with no scope blob, or a default/empty protobuf Scope whose
         * specification_id never got populated (same-block gRPC miss).
         */
        fun findWithMissingScope() = transaction {
            """
                SELECT id
                FROM nft_scope
                WHERE scope IS NULL
                   OR COALESCE(scope ->> 'specification_id', '') = ''
            """.trimIndent().execAndMap {
                NftScopeRecord[it.getInt("id")]
            }
        }

        /**
         * Keyset page of non-deleted scopes for the on-chain NAV snapshot job.
         * One row per address (prefers a populated specification_id, then lowest id).
         */
        fun findActiveScopesAfter(afterAddress: String, limit: Int): List<ActiveNftScope> =
            findActiveScopesAfter(afterAddress, limit, specificationIds = null)

        /**
         * Keyset page of non-deleted scopes, optionally limited to nft_scope
         * JSON specification_id values in [specificationIds].
         * Distinct on address so duplicate nft_scope rows are not walked twice.
         */
        fun findActiveScopesAfter(
            afterAddress: String,
            limit: Int,
            specificationIds: Set<String>?
        ): List<ActiveNftScope> = transaction {
            if (specificationIds != null && specificationIds.isEmpty()) return@transaction emptyList()
            val specFilter = specificationIds?.let {
                "AND scope ->> 'specification_id' IN (${it.joinToString(", ") { "?" }})"
            } ?: ""
            val query = """
                SELECT DISTINCT ON (address)
                    id, uuid, address, scope ->> 'specification_id' AS specification_id
                FROM nft_scope
                WHERE deleted = false AND address > ?
                  $specFilter
                ORDER BY address,
                  CASE WHEN COALESCE(scope ->> 'specification_id', '') <> '' THEN 0 ELSE 1 END,
                  id
                LIMIT ?
            """.trimIndent()

            val arguments = mutableListOf<Pair<ColumnType, *>>(
                Pair(VarCharColumnType(128), afterAddress)
            )
            specificationIds?.forEach { arguments.add(Pair(TextColumnType(), it)) }
            arguments.add(Pair(IntegerColumnType(), limit))

            query.execAndMap(arguments) {
                ActiveNftScope(
                    id = it.getInt("id"),
                    uuid = it.getString("uuid"),
                    address = it.getString("address"),
                    specificationId = it.getString("specification_id")
                )
            }
        }

        /**
         * Returns a set of scope addresses that have value_owner_address in the given set of addresses
         */
        fun findScopeAddressesByValueOwners(valueOwnerAddresses: Set<String>): Set<String> = transaction {
            if (valueOwnerAddresses.isEmpty()) return@transaction emptySet()

            val query = """
                SELECT address FROM nft_scope
                WHERE scope ->> 'value_owner_address' IN (${valueOwnerAddresses.joinToString(", ") { "?" }})
            """.trimIndent()

            query.execAndMap(
                valueOwnerAddresses.map { Pair(TextColumnType(), it) }
            ) { it.getString("address") }.toSet()
        }

        fun insertOrUpdate(uuid: String, address: String, scope: Scope) =
            transaction {
                findByUuid(uuid)?.apply {
                    this.scope = scope
                } ?: NftScopeTable.insertAndGetId {
                    it[this.uuid] = uuid
                    it[this.address] = address
                    it[this.scope] = scope
                }.let { findById(it)!! }
            }

        fun markDeleted(uuid: String) = transaction {
            findByUuid(uuid)?.apply { this.deleted = true }
        }
    }

    var uuid by NftScopeTable.uuid
    var address by NftScopeTable.address
    var deleted by NftScopeTable.deleted
    var scope by NftScopeTable.scope
}

data class ActiveNftScope(
    val id: Int,
    val uuid: String,
    val address: String,
    val specificationId: String? = null
)

object NftScopeSpecTable : IntIdTable(name = "nft_scope_spec") {
    val uuid = varchar("uuid", 128)
    val address = varchar("address", 128)
    val deleted = bool("deleted").default(false)
}

class NftScopeSpecRecord(id: EntityID<Int>) : IntEntity(id) {
    companion object : IntEntityClass<NftScopeSpecRecord>(NftScopeSpecTable) {

        fun findByUuid(uuid: String) = transaction {
            NftScopeSpecRecord.find { NftScopeSpecTable.uuid eq uuid }.firstOrNull()
        }

        fun findByAddress(address: String) = transaction {
            NftScopeSpecRecord.find { NftScopeSpecTable.address eq address }.firstOrNull()
        }

        fun getOrInsert(uuid: String, address: String) =
            transaction {
                findByUuid(uuid) ?: NftScopeSpecTable.insertAndGetId {
                    it[this.uuid] = uuid
                    it[this.address] = address
                }.let { findById(it)!! }
            }

        fun markDeleted(uuid: String, address: String) = transaction {
            (findByUuid(uuid) ?: getOrInsert(uuid, address)).apply { this.deleted = true }
        }
    }

    var uuid by NftScopeSpecTable.uuid
    var address by NftScopeSpecTable.address
    var deleted by NftScopeSpecTable.deleted
}

object NftContractSpecTable : IntIdTable(name = "nft_contract_spec") {
    val uuid = varchar("uuid", 128)
    val address = varchar("address", 128)
    val deleted = bool("deleted").default(false)
}

class NftContractSpecRecord(id: EntityID<Int>) : IntEntity(id) {
    companion object : IntEntityClass<NftContractSpecRecord>(NftContractSpecTable) {

        fun findByUuid(uuid: String) = transaction {
            NftContractSpecRecord.find { NftContractSpecTable.uuid eq uuid }.firstOrNull()
        }

        fun getOrInsert(uuid: String, address: String) =
            transaction {
                findByUuid(uuid) ?: NftContractSpecTable.insertAndGetId {
                    it[this.uuid] = uuid
                    it[this.address] = address
                }.let { findById(it)!! }
            }

        fun markDeleted(uuid: String, address: String) = transaction {
            (findByUuid(uuid) ?: getOrInsert(uuid, address)).apply { this.deleted = true }
        }
    }

    var uuid by NftContractSpecTable.uuid
    var address by NftContractSpecTable.address
    var deleted by NftContractSpecTable.deleted
}

enum class ScopeTransferType {
    VALUE_OWNER_INITIAL,
    VALUE_OWNER_TRANSFER
}

object NftScopeVOTransferTable : IntIdTable(name = "nft_scope_value_owner_transfer") {
    val scopeId = integer("scope_id")
    val scopeAddr = varchar("scope_addr", 128)
    val address = varchar("address", 256)
    val txId = reference("tx_id", TxCacheTable)
    val blockHeight = integer("block_height")
    val txHash = varchar("tx_hash", 64)
}

class NftScopeVOTransferRecord(id: EntityID<Int>) : IntEntity(id) {
    companion object : IntEntityClass<NftScopeVOTransferRecord>(NftScopeVOTransferTable) {

        fun findByUniqueKey(scopeId: Int, address: String, txId: Int) = transaction {
            NftScopeVOTransferRecord.find {
                (NftScopeVOTransferTable.scopeId eq scopeId) and
                    (NftScopeVOTransferTable.address eq address) and
                    (NftScopeVOTransferTable.txId eq txId)
            }
                .firstOrNull()
        }

        fun getOrInsert(transferObj: NftVOTransferObj) =
            transaction {
                findByUniqueKey(
                    transferObj.scope.id.value,
                    transferObj.address,
                    transferObj.tx.id.value
                )
                    ?: NftScopeVOTransferTable.insertAndGetId {
                        it[this.scopeId] = transferObj.scope.id.value
                        it[this.scopeAddr] = transferObj.scope.address
                        it[this.address] = transferObj.address
                        it[this.txId] = transferObj.tx.id
                        it[this.blockHeight] = transferObj.tx.height
                        it[this.txHash] = transferObj.tx.hash
                    }.let { findById(it)!! }
            }

        fun findByScopeAddr(addr: String) = transaction {
            NftScopeVOTransferRecord.find { NftScopeVOTransferTable.scopeAddr eq addr }
                .orderBy(Pair(NftScopeVOTransferTable.blockHeight, SortOrder.ASC))
                .toList()
        }
    }

    var scopeId by NftScopeVOTransferTable.scopeId
    var scopeAddr by NftScopeVOTransferTable.scopeAddr
    var address by NftScopeVOTransferTable.address
    var txId by TxCacheRecord referencedOn NftScopeVOTransferTable.txId
    var blockHeight by NftScopeVOTransferTable.blockHeight
    var txHash by NftScopeVOTransferTable.txHash
}
