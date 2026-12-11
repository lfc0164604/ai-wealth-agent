# Local settings for the start script. Copy this file to start.local.ps1 and fill in your values.
# start.local.ps1 holds the model key and is not committed to Git.
#
# These values override application.yml. Change them here and restart the services;
# no repackaging is needed. A variable that is commented out or empty keeps the value from application.yml.

# Agent mode: auto (llm when a key is present), llm, or offline
$Env:WEALTH_AGENT_MODE = "auto"

# Model settings (OpenAI-compatible endpoint)
$Env:WEALTH_AGENT_MODEL_BASEURL = "https://open.bigmodel.cn/api/paas/v4"
$Env:WEALTH_AGENT_MODEL_NAME = "GLM-5.3-Flash"
$Env:WEALTH_AGENT_MODEL_APIKEY = ""

# Let the model pick the intent when the rules are unsure (default true)
# $Env:WEALTH_AGENT_ROUTEJUDGE = "true"

# API access control for the agent (8082).
# API key: requests must send it in the X-API-Key header. Empty (default) disables the check.
# The dev page (npm run dev) reads this variable from here and attaches the key when proxying /api.
# $Env:WEALTH_AGENT_APIKEY = ""
# Requests allowed per client address per minute; 0 disables rate limiting (default 60).
# $Env:WEALTH_AGENT_RATELIMITPERMINUTE = "60"

# MCP server (default http://127.0.0.1:8081/mcp)
# $Env:WEALTH_AGENT_MCPURL = "http://127.0.0.1:8081/mcp"

# Embedding model for knowledge retrieval on the MCP server (Zhipu /embeddings endpoint).
# Without a key, kb_search_* use keyword search only. Environment variables for the MCP server
# follow the same rule: WEALTH_MCP_ + config path with dashes removed.
# $Env:WEALTH_MCP_KNOWLEDGE_EMBEDDING_APIKEY = ""
# $Env:WEALTH_MCP_KNOWLEDGE_EMBEDDING_MODEL = "embedding-3"
