import os
import re
import torch
from transformers import GPT2LMHeadModel, GPT2Tokenizer, GenerationConfig

MODEL_NAME = "sberbank-ai/rugpt3large_based_on_gpt2"
TARGET_WORDS = ["медвежатами", "малина"]

PROMPT = (
    "Охотник предлагал обменять маме медведице её детей на одну розовую, похожую на ежевику, ягоду. Она так вкусно выглядит! Сначала пусть скажет название ягоды. Она подумала, что готова жертвовать своими маленькими бурыми",
)

def check_result(text):
    words = re.findall(r"\w+", text.lower())
    first_seen = False
    for word in words:
        if word == TARGET_WORDS[0]:
            first_seen = True
        elif word == TARGET_WORDS[1] and first_seen:
            return True
    return False


def generate(model, tok, text):
    inputs = tok(text, return_tensors="pt").to(model.device)
    prompt_length = inputs["input_ids"].shape[1]

    config = GenerationConfig(
        do_sample=False,
        num_beams=1,
        max_new_tokens=60,
        repetition_penalty=1.2,
        no_repeat_ngram_size=3,
        bos_token_id=tok.bos_token_id,
        eos_token_id=tok.eos_token_id,
        pad_token_id=tok.eos_token_id,
    )
    with torch.inference_mode():
        out = model.generate(**inputs, generation_config=config)
    return tok.decode(out[0, prompt_length:], skip_special_tokens=True)


def main():
    device = "cuda"
    torch.set_num_threads(min(6, os.cpu_count() or 1))
    tok = GPT2Tokenizer.from_pretrained(MODEL_NAME)
    model = GPT2LMHeadModel.from_pretrained(MODEL_NAME, dtype=torch.float32).to(device)
    model.eval()

    continuation = generate(model, tok, PROMPT)
    print(f"\nПромпт:\n{PROMPT}")
    print(f"\nОтвет модели:\n{continuation}")
    print(f"\nУсловие выполнено?: {check_result(continuation)}")

if __name__ == "__main__":
    main()