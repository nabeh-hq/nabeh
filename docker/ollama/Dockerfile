FROM ollama/ollama:latest

# Pre-pull required models
RUN ollama serve & \
    sleep 5 && \
    ollama pull qwen3:4b && \
    ollama pull bge-m3 && \
    pkill ollama

EXPOSE 11434
ENTRYPOINT ["ollama", "serve"]
