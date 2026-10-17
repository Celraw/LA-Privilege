package com.latools.privilege.data.repository

import com.latools.privilege.data.model.Module
import com.latools.privilege.data.model.ModuleUpdateInfo

interface ModuleRepository {
    suspend fun getModules(): Result<List<Module>>
    suspend fun checkUpdate(module: Module): Result<ModuleUpdateInfo>
}
