"""CRADEL Model Factory — unified intelligence pipeline.

Teachers (Qwen3-VL, GPT-OSS-120B, DeepSeek-VL2) are development-time knowledge
sources only. The single deployable artefact is ONE student model,
CRADEL-INTELLIGENCE, distilled and fine-tuned from them.
"""

FACTORY_VERSION = "1.0.0"
STUDENT_NAME = "CRADEL-INTELLIGENCE"
