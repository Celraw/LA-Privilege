package com.latools.privilege.data.repository

import com.latools.privilege.data.model.RepoModule

interface ModuleRepoRepository {
    suspend fun fetchModules(): Result<List<RepoModule>>
}
