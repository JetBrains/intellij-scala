@file:OptIn(EntityStorageInstrumentationApi::class)

package com.intellij.entities.impl

import com.intellij.entities.ModuleExtensionWorkspaceEntity
import com.intellij.entities.SbtModuleEntity
import com.intellij.entities.SbtModuleEntityBuilder
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntityBuilder
import com.intellij.platform.workspace.storage.*
import com.intellij.platform.workspace.storage.impl.ModifiableWorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityData
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.metadata.model.EntityMetadata
import com.intellij.platform.workspace.storage.url.VirtualFileUrl

@GeneratedCodeApiVersion(3)
@GeneratedCodeImplVersion(7)
@OptIn(WorkspaceEntityInternalApi::class)
internal class SbtModuleEntityImpl(private val dataSource: SbtModuleEntityData) : SbtModuleEntity, WorkspaceEntityBase(dataSource) {
  private companion object {
    internal val MODULE_CONNECTION_ID: ConnectionId = ConnectionId.create(ModuleEntity::class.java, ModuleExtensionWorkspaceEntity::class.java, ConnectionId.ConnectionType.ABSTRACT_ONE_TO_ONE, false)
    private val connections = listOf<ConnectionId>(MODULE_CONNECTION_ID)
  }

  override val module: ModuleEntity
    get() = getParent(MODULE_CONNECTION_ID) ?: error("Parent module not found for ModuleExtensionWorkspaceEntity")
  override val sbtModuleId: String
    get() {
      readField("sbtModuleId")
      return dataSource.sbtModuleId
    }
  override val buildURI: String
    get() {
      readField("buildURI")
      return dataSource.buildURI
    }
  override val baseDirectory: VirtualFileUrl
    get() {
      readField("baseDirectory")
      return dataSource.baseDirectory
    }
  override val entitySource: EntitySource
    get() {
      readField("entitySource")
      return dataSource.entitySource
    }

  override fun connectionIdList(): List<ConnectionId> {
    return connections
  }

  internal class Builder(result: SbtModuleEntityData?) : ModifiableWorkspaceEntityBase<SbtModuleEntity, SbtModuleEntityData>(result), SbtModuleEntityBuilder {
    internal constructor() : this(SbtModuleEntityData())

    override fun checkInitialization() {
      if (!getEntityData().isEntitySourceInitialized()) {
        error("Field WorkspaceEntity#entitySource should be initialized")
      }
      if (getParent(MODULE_CONNECTION_ID) == null) {
        error("Field ModuleExtensionWorkspaceEntity#module should be initialized")
      }
      if (!getEntityData().isSbtModuleIdInitialized()) {
        error("Field SbtModuleEntity#sbtModuleId should be initialized")
      }
      if (!getEntityData().isBuildURIInitialized()) {
        error("Field SbtModuleEntity#buildURI should be initialized")
      }
      if (!getEntityData().isBaseDirectoryInitialized()) {
        error("Field SbtModuleEntity#baseDirectory should be initialized")
      }
    }

    override fun connectionIdList(): List<ConnectionId> {
      return connections
    }

    override fun relabel(dataSource: WorkspaceEntity, parents: Set<WorkspaceEntity>?) {
      dataSource as SbtModuleEntity
      if (this.entitySource != dataSource.entitySource) this.entitySource = dataSource.entitySource
      if (this.sbtModuleId != dataSource.sbtModuleId) this.sbtModuleId = dataSource.sbtModuleId
      if (this.buildURI != dataSource.buildURI) this.buildURI = dataSource.buildURI
      if (this.baseDirectory != dataSource.baseDirectory) this.baseDirectory = dataSource.baseDirectory
      updateChildToParentReferences(parents)
    }

    override var module: ModuleEntityBuilder
      get() = getParent(MODULE_CONNECTION_ID) as? ModuleEntityBuilder ?: error("module is null for ModuleExtensionWorkspaceEntity")
      set(value) {
        changeParent(value, MODULE_CONNECTION_ID)
        addChangedProperty("module")
      }
    override var sbtModuleId: String
      get() = getEntityData().sbtModuleId
      set(value) {
        checkModificationAllowed()
        getEntityData(true).sbtModuleId = value
        addChangedProperty("sbtModuleId")
      }
    override var buildURI: String
      get() = getEntityData().buildURI
      set(value) {
        checkModificationAllowed()
        getEntityData(true).buildURI = value
        addChangedProperty("buildURI")
      }
    override var baseDirectory: VirtualFileUrl
      get() = getEntityData().baseDirectory
      set(value) {
        checkModificationAllowed()
        getEntityData(true).baseDirectory = value
        addChangedProperty("baseDirectory")
      }

    override fun getEntityClass(): Class<SbtModuleEntity> = SbtModuleEntity::class.java
  }
}

@OptIn(WorkspaceEntityInternalApi::class)
internal class SbtModuleEntityData : WorkspaceEntityData<SbtModuleEntity>() {
  lateinit var sbtModuleId: String
  lateinit var buildURI: String
  lateinit var baseDirectory: VirtualFileUrl
  internal fun isSbtModuleIdInitialized(): Boolean = ::sbtModuleId.isInitialized
  internal fun isBuildURIInitialized(): Boolean = ::buildURI.isInitialized
  internal fun isBaseDirectoryInitialized(): Boolean = ::baseDirectory.isInitialized
  override fun newInstance(): SbtModuleEntity = SbtModuleEntityImpl(this)
  override fun newBuilderInstance(): ModifiableWorkspaceEntityBase<SbtModuleEntity, *> = SbtModuleEntityImpl.Builder(null)
  override fun getMetadata(): EntityMetadata {
    return MetadataStorageImpl.getMetadataByTypeFqn("com.intellij.entities.SbtModuleEntity") as EntityMetadata
  }

  override fun getEntityInterface(): Class<out WorkspaceEntity> {
    return SbtModuleEntity::class.java
  }

  override fun createDetachedEntity(parents: List<WorkspaceEntityBuilder<*>>): WorkspaceEntityBuilder<*> {
    return SbtModuleEntity(sbtModuleId, buildURI, baseDirectory, entitySource) {
      parents.filterIsInstance<ModuleEntityBuilder>().singleOrNull()?.let { this.module = it }
    }
  }

  override fun getRequiredParents(): List<Class<out WorkspaceEntity>> {
    val res = mutableListOf<Class<out WorkspaceEntity>>()
    res.add(ModuleEntity::class.java)
    return res
  }

  override fun equals(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as SbtModuleEntityData
    if (this.entitySource != other.entitySource) return false
    if (this.sbtModuleId != other.sbtModuleId) return false
    if (this.buildURI != other.buildURI) return false
    if (this.baseDirectory != other.baseDirectory) return false
    return true
  }

  override fun equalsIgnoringEntitySource(other: Any?): Boolean {
    if (other == null) return false
    if (this.javaClass != other.javaClass) return false
    other as SbtModuleEntityData
    if (this.sbtModuleId != other.sbtModuleId) return false
    if (this.buildURI != other.buildURI) return false
    if (this.baseDirectory != other.baseDirectory) return false
    return true
  }

  override fun hashCode(): Int {
    var result = entitySource.hashCode()
    result = 31 * result + sbtModuleId.hashCode()
    result = 31 * result + buildURI.hashCode()
    result = 31 * result + baseDirectory.hashCode()
    return result
  }

  override fun hashCodeIgnoringEntitySource(): Int {
    var result = javaClass.hashCode()
    result = 31 * result + sbtModuleId.hashCode()
    result = 31 * result + buildURI.hashCode()
    result = 31 * result + baseDirectory.hashCode()
    return result
  }
}
