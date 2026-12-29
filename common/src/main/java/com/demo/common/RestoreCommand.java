package com.demo.common;

import jakarta.validation.constraints.NotBlank;

/** 补偿指令：按 deductionId 把一次成功扣减加回去。同一把键重复补偿是空操作。 */
public record RestoreCommand(@NotBlank String deductionId) {
}
