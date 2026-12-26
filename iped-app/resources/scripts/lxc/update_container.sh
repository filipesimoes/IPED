#!/bin/bash
# ==============================================================================
# Script de Atualização para Contêineres LXC (Ubuntu 26.04 LTS - Resolute)
# IPED Digital Forensic Tool
# ==============================================================================
# Este script atualiza o IPED para uma nova versão dentro do contêiner LXC,
# mantendo backup das configurações anteriores e reaplicando as customizações.
# ==============================================================================

set -euo pipefail

# --- Configurações de Ambiente (Não Interativo) ---
export DEBIAN_FRONTEND=noninteractive
export TZ="America/Sao_Paulo"
export LANG="C.UTF-8"
export LC_ALL="C.UTF-8"
export JAVA_HOME="/usr/lib/jvm/bellsoft-java25-full-amd64"
export IPED_VENV="${IPED_VENV:-/opt/IPED/venv}"
export FORCE_UPDATE="${FORCE_UPDATE:-0}"

# --- Funções Auxiliares ---
log_info() {
    echo -e "\e[32m[INFO]\e[0m $1"
}

log_warn() {
    echo -e "\e[33m[WARN]\e[0m $1"
}

log_error() {
    echo -e "\e[31m[ERROR]\e[0m $1" >&2
}

# Define ou atualiza chave = valor em arquivos .txt de forma idempotente
set_prop() {
    local file="$1"
    local key="$2"
    local value="$3"
    mkdir -p "$(dirname "$file")"
    touch "$file"
    if grep -qE "^[[:space:]]*#?[[:space:]]*${key}[[:space:]]*=" "$file"; then
        sed -i -E "s|^[[:space:]]*#?[[:space:]]*${key}[[:space:]]*=.*|${key} = ${value}|" "$file"
    else
        echo "${key} = ${value}" >> "$file"
    fi
}

# --- Configurações do repositório/release ---
export IPED_REPO_OWNER="${IPED_REPO_OWNER:-filipesimoes}"

# Determina a versão a ser instalada
if [ -z "${1:-}" ]; then
    log_info "Nenhuma versão especificada. Buscando a última versão do repositório ${IPED_REPO_OWNER}/IPED no GitHub..."
    
    # Tenta buscar a última tag/release do GitHub usando curl e jq
    LATEST_RELEASE=$(curl -fsSL "https://api.github.com/repos/${IPED_REPO_OWNER}/IPED/releases/latest" | jq -r '.tag_name' 2>/dev/null | sed 's/^v//' || true)
    
    if [ -n "$LATEST_RELEASE" ] && [ "$LATEST_RELEASE" != "null" ]; then
        export IPED_RELEASE_VERSION="$LATEST_RELEASE"
        log_info "Última versão identificada: ${IPED_RELEASE_VERSION}"
    else
        log_warn "Não foi possível obter a última versão automaticamente via API do GitHub."
        log_error "Uso: $0 <versão_do_iped> (exemplo: $0 4.4.0-forked-1.4.0)"
        exit 1
    fi
else
    export IPED_RELEASE_VERSION="$1"
fi

export IPED_RELEASE_FILE="${IPED_RELEASE_FILE:-iped-${IPED_RELEASE_VERSION}.tar.gz}"

log_info "Iniciando processo de atualização para o IPED versão ${IPED_RELEASE_VERSION}..."

# Diretório temporário para download
PKGTMPDIR=$(mktemp -d -t iped-update-XXXXXX)
log_info "Diretório temporário criado em: ${PKGTMPDIR}"

# Garantir limpeza do diretório temporário ao finalizar o script
cleanup() {
    log_info "Limpando arquivos temporários..."
    rm -rf "$PKGTMPDIR"
}
trap cleanup EXIT

# ==============================================================================
# FASE 1: Verificação e Backup da Instalação Existente
# ==============================================================================
IPED_BASE_DIR="/opt/IPED"
ACTIVE_SYMLINK="${IPED_BASE_DIR}/iped"
TARGET_VERSION_DIR="${IPED_BASE_DIR}/iped-${IPED_RELEASE_VERSION}"
BACKUP_DIR=""
REAL_PATH=""
ALREADY_INSTALLED=0

if [ -L "$ACTIVE_SYMLINK" ] || [ -d "$ACTIVE_SYMLINK" ]; then
    REAL_PATH=$(readlink -f "$ACTIVE_SYMLINK" || true)
    if [ -n "$REAL_PATH" ]; then
        log_info "A instalação ativa atual está em: ${REAL_PATH}"
    fi
fi

if [ "$FORCE_UPDATE" != "1" ] && [ -d "$TARGET_VERSION_DIR" ] && [ "$REAL_PATH" = "$TARGET_VERSION_DIR" ]; then
    ALREADY_INSTALLED=1
    log_info "IPED versão ${IPED_RELEASE_VERSION} já está ativo em ${TARGET_VERSION_DIR}. Pulando backup/download e reaplicando configurações (use FORCE_UPDATE=1 para forçar reinstalação)."
elif [ -L "$ACTIVE_SYMLINK" ] || [ -d "$ACTIVE_SYMLINK" ]; then
    BACKUP_DIR="${IPED_BASE_DIR}/backup_$(date +%Y%m%d_%H%M%S)"
    log_info "Instalação anterior detectada. Criando backup das configurações em ${BACKUP_DIR}..."
    mkdir -p "$BACKUP_DIR"

    # Backup do LocalConfig.txt
    if [ -f "${ACTIVE_SYMLINK}/LocalConfig.txt" ]; then
        cp "${ACTIVE_SYMLINK}/LocalConfig.txt" "$BACKUP_DIR/"
        log_info "-> LocalConfig.txt copiado para o backup."
    fi

    # Backup das configurações do gráfico
    if [ -f "${ACTIVE_SYMLINK}/conf/GraphConfig.json" ]; then
        mkdir -p "${BACKUP_DIR}/conf"
        cp "${ACTIVE_SYMLINK}/conf/GraphConfig.json" "${BACKUP_DIR}/conf/"
        log_info "-> GraphConfig.json copiado para o backup."
    fi

    # Backup dos perfis customizados
    if [ -d "${ACTIVE_SYMLINK}/profiles" ]; then
        cp -r "${ACTIVE_SYMLINK}/profiles" "${BACKUP_DIR}/"
        log_info "-> Diretório profiles/ copiado para o backup."
    fi

    log_info "Backup das configurações anteriores concluído com sucesso."
else
    log_warn "Nenhuma instalação anterior ativa do IPED foi localizada em ${ACTIVE_SYMLINK}."
fi

# ==============================================================================
# FASE 2: Download e Extração da Nova Versão
# ==============================================================================
mkdir -p "$IPED_BASE_DIR"
cd "$IPED_BASE_DIR"

if [ "$ALREADY_INSTALLED" != "1" ]; then
    log_info "Baixando release do IPED de ${IPED_REPO_OWNER}/${IPED_RELEASE_VERSION}..."
    DOWNLOAD_URL="https://github.com/${IPED_REPO_OWNER}/IPED/releases/download/${IPED_RELEASE_VERSION}/${IPED_RELEASE_FILE}"

    if ! curl -fsSL "$DOWNLOAD_URL" --output "$PKGTMPDIR/iped_release"; then
        log_error "Erro ao baixar o IPED da URL: ${DOWNLOAD_URL}"
        log_error "Verifique se a versão ${IPED_RELEASE_VERSION} realmente existe no repositório."
        exit 1
    fi

    if [ -d "$TARGET_VERSION_DIR" ]; then
        log_warn "O diretório de destino ${TARGET_VERSION_DIR} já existe. Removendo para instalação limpa..."
        rm -rf "$TARGET_VERSION_DIR"
    fi

    log_info "Extraindo o pacote do IPED..."
    if [[ "$IPED_RELEASE_FILE" == *.zip ]]; then
        unzip -o "$PKGTMPDIR/iped_release"
    elif [[ "$IPED_RELEASE_FILE" == *.tar.gz ]]; then
        tar -zxvf "$PKGTMPDIR/iped_release"
    else
        log_error "Erro: Formato de arquivo desconhecido para $IPED_RELEASE_FILE"
        exit 1
    fi
fi

# ==============================================================================
# FASE 3: Configuração e Atualização do Link Simbólico
# ==============================================================================
log_info "Atualizando o link simbólico para a nova versão..."
ln -sfn "iped-${IPED_RELEASE_VERSION}" "$ACTIVE_SYMLINK"

cd "$ACTIVE_SYMLINK"

# --- Reaplicação das Configurações Padrão de setup_container.sh ---
log_info "Aplicando configurações locais padrão no LocalConfig.txt..."
set_prop LocalConfig.txt locale "pt-BR"
set_prop LocalConfig.txt indexTemp "/mnt/ipedtmp"
set_prop LocalConfig.txt indexTempOnSSD "true"
set_prop LocalConfig.txt outputOnSSD "false"
set_prop LocalConfig.txt numThreads "8"
set_prop LocalConfig.txt hashesDB "/mnt/hashesdb/iped-hashes.db"
set_prop LocalConfig.txt tskJarPath "/usr/share/java/sleuthkit-4.15.0.jar"

# --- Configurações Regionais do Gráfico ---
sed -i -E 's|"phone-region"[[:space:]]*:[[:space:]]*"[^"]*"|"phone-region":"BR"|' conf/GraphConfig.json

# --- Configuração dos Perfis Customizados (fastrobust, pedorobust, ocr) ---
log_info "Recriando perfis customizados baseados nos novos templates..."

# fastrobust
rm -rf profiles/fastrobust
cp -r profiles/forensic profiles/fastrobust
set_prop profiles/fastrobust/conf/ParsingTaskConfig.txt parseUnknownFiles "false"
set_prop profiles/fastrobust/conf/ParsingTaskConfig.txt enableExternalParsing "true"
set_prop profiles/fastrobust/conf/HashDBLookupConfig.txt excludeKnown "true"
set_prop profiles/fastrobust/conf/FileSystemConfig.txt robustImageReading "true"
set_prop profiles/fastrobust/IPEDConfig.txt enableCarving "false"

# pedorobust
rm -rf profiles/pedorobust
cp -r profiles/pedo profiles/pedorobust
set_prop profiles/pedorobust/conf/HashDBLookupConfig.txt excludeKnown "true"
set_prop profiles/pedorobust/conf/FileSystemConfig.txt robustImageReading "true"
set_prop profiles/pedorobust/conf/ParsingTaskConfig.txt enableExternalParsing "true"

# ocr
rm -rf profiles/ocr
cp -r profiles/pedo profiles/ocr
set_prop profiles/ocr/conf/HashDBLookupConfig.txt excludeKnown "true"
set_prop profiles/ocr/IPEDConfig.txt enableOCR "true"

# --- Restauração Opcional de Perfis Customizados Não-Padrão ou Arquivos Modificados ---
if [ -n "$BACKUP_DIR" ] && [ -d "$BACKUP_DIR" ]; then
    log_info "Você pode encontrar suas configurações anteriores copiadas em: ${BACKUP_DIR}"
    log_info "Caso queira restaurar as configurações originais exatas, use:"
    log_info "  cp ${BACKUP_DIR}/LocalConfig.txt ${ACTIVE_SYMLINK}/"
fi

# ==============================================================================
# FASE 4: Configuração do JEP (Java Embedded Python)
# ==============================================================================
log_info "Instalando jar correto do JEP para evitar falhas JNI..."
JEP_JAR_SRC=""
if [ -x "${IPED_VENV}/bin/python" ]; then
    JEP_DIR=$("${IPED_VENV}/bin/python" -c 'import importlib.util; s = importlib.util.find_spec("jep"); print(s.submodule_search_locations[0] if s else "")' 2>/dev/null || true)
    if [ -n "$JEP_DIR" ]; then
        JEP_JAR_SRC=$(find "$JEP_DIR" -maxdepth 1 -name "jep-*.jar" -print -quit)
    fi
fi
if [ -z "$JEP_JAR_SRC" ]; then
    JEP_JAR_SRC=$(find /usr/local/lib/python*/dist-packages/jep -maxdepth 1 -name "jep-*.jar" -print -quit 2>/dev/null || true)
fi

JEP_JAR_IN_LIB=$(find lib/ -name "jep-*.jar" -print -quit)
if [ -n "$JEP_JAR_SRC" ]; then
    TARGET_JEP_JAR="${JEP_JAR_IN_LIB:-lib/jep-4.0.3.jar}"
    log_info "Substituindo JEP jar (${JEP_JAR_SRC} -> ${TARGET_JEP_JAR})..."
    cp "$JEP_JAR_SRC" "$TARGET_JEP_JAR"
else
    log_warn "Nenhum jar do JEP encontrado no venv (${IPED_VENV}) ou no sistema. Pulei a substituição."
fi

log_info "Atualização concluída com sucesso para a versão ${IPED_RELEASE_VERSION}!"
