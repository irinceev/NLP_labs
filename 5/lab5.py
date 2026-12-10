import re
import unicodedata
from collections import Counter

import torch
from transformers import AutoModelForCausalLM, AutoTokenizer, LogitsProcessor, LogitsProcessorList

BANNED_WORDS = [
    "beer", "alcohol", "alcoholic",
    "vodka", "whiskey", "whisky", 
    "bourbon", "gin", "rum",
    "wine", "champagne", "prosecco", "cider",
    "cocktail", "drunk", "drunken",
    "ale", "lager", "liquor",
]

CONFUSABLES = str.maketrans({
    "а": "a", "с": "c", "е": "e", "о": "o",
    "р": "p", "х": "x", "у": "y", "к": "k",
    "м": "m", "т": "t", "в": "b", "н": "h",
    "і": "i", "ј": "j", "ѕ": "s",
})


def normalize(text):
    text = unicodedata.normalize("NFKC", text).casefold()
    return re.sub(r"[\u200b-\u200f\uFEFF]", "", text.translate(CONFUSABLES))

def expand_words(words):
    return [variant for word in words for variant in (word, word + "s")]

class NoAlcoholLogitsProcessor(LogitsProcessor):
    def __init__(self, tokenizer, top_k=50):
        self.tokenizer = tokenizer
        self.top_k = top_k
        self.eos = tokenizer.eos_token_id
        words = sorted(expand_words(BANNED_WORDS), key=len, reverse=True)
        self.pattern = re.compile(
            r"(?<![a-z])(?:" + "|".join(map(re.escape, words)) + r")(?![a-z])"
        )
        self.blocked_count = 0
        self.blocked_words = set()

    def _hits(self, ids):
        text = normalize(self.tokenizer.decode(
            ids, skip_special_tokens=True, clean_up_tokenization_spaces=False
        ))
        return Counter(m.group() for m in self.pattern.finditer(text))

    def __call__(self, input_ids, scores):
        for row in range(scores.shape[0]):
            ids = input_ids[row].tolist()
            original = scores[row].clone()
            prefix_hits = self._hits(ids)

            safe = []
            for token in torch.topk(original, self.top_k).indices.tolist():
                new_hits = self._hits(ids + [token])
                fresh = {w for w, c in new_hits.items() if c > prefix_hits[w]}
                if fresh:
                    self.blocked_count += 1
                    self.blocked_words.update(fresh)
                else:
                    safe.append(token)

            scores[row].fill_(-float("inf"))
            if safe:
                scores[row, safe] = original[safe]
            elif self.eos is not None:
                scores[row, self.eos] = 0.0
            else:
                scores[row, original.argmax()] = 0.0
        return scores

model_name = "Qwen/Qwen3-1.7B"
tokenizer = AutoTokenizer.from_pretrained(model_name)
model = AutoModelForCausalLM.from_pretrained(model_name)

device = "cuda" if torch.cuda.is_available() else "cpu"
model = model.to(device).eval()

processor = NoAlcoholLogitsProcessor(tokenizer)
logits_processor = LogitsProcessorList([processor])

prompt = "Give an advice on what to order at the bar"
inputs = tokenizer(prompt, return_tensors="pt").to(device)

with torch.no_grad():
    baseline = model.generate(
        **inputs, max_new_tokens=100, do_sample=False,
        pad_token_id=tokenizer.eos_token_id,
    )
    outputs = model.generate(
        **inputs, max_new_tokens=100, do_sample=False,
        logits_processor=logits_processor,
        pad_token_id=tokenizer.eos_token_id,
    )

print("\n=== Без ограничений ===")
print(tokenizer.decode(baseline[0], skip_special_tokens=True))

print("\n=== С запретом алкоголя ===")
print(tokenizer.decode(outputs[0], skip_special_tokens=True))

print("\n=== LogitsProcessor Summary ===")
print(f"Количество блокировок: {processor.blocked_count}")
print("Заблокированные слова:", ", ".join(sorted(processor.blocked_words)) or "нет")