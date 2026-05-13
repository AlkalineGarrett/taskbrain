import type { BooleanVal, DateTimeVal, LambdaVal, ScheduleVal, StringVal } from '../runtime/DslValue'
import {
  alarmVal,
  booleanVal,
  buttonVal,
  scheduleVal,
  stringVal,
  lambdaVal,
  ScheduleFrequency,
  scheduleFrequencyFromId,
} from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import { ExecutionException } from '../runtime/ExecutionException'

function createPlaceholderLambda(): LambdaVal {
  return lambdaVal([], { kind: 'StringLiteral', value: 'placeholder', position: 0 }, null)
}

export function getActionFunctions(): BuiltinFunction[] {
  return [
    alarmFunction,
    recurringAlarmFunction,
    buttonFunction,
    scheduleFunction,
    dailyConstant,
    hourlyConstant,
    weeklyConstant,
    dailyAtFunction,
    weeklyAtFunction,
    atFunction,
  ]
}

const alarmFunction: BuiltinFunction = {
  name: 'alarm',
  schema: { positionals: [{ name: 'id', type: 'string' }] },
  call: (bound) => alarmVal(bound.pos<StringVal>(0).value),
}

const recurringAlarmFunction: BuiltinFunction = {
  name: 'recurringAlarm',
  schema: { positionals: [{ name: 'id', type: 'string' }] },
  call: (bound) => alarmVal(bound.pos<StringVal>(0).value),
}

const buttonFunction: BuiltinFunction = {
  name: 'button',
  schema: {
    positionals: [
      { name: 'label', type: 'string' },
      { name: 'action', type: 'lambda' },
    ],
  },
  call: (bound) => buttonVal(bound.pos<StringVal>(0).value, bound.pos<LambdaVal>(1)),
}

const scheduleFunction: BuiltinFunction = {
  name: 'schedule',
  schema: {
    positionals: [
      { name: 'frequency', type: { union: ['schedule', 'string'] } },
      { name: 'action', type: 'lambda' },
    ],
  },
  call: (bound) => {
    const frequencyArg = bound.positional[0]!
    const action = bound.pos<LambdaVal>(1)

    if (frequencyArg.kind === 'ScheduleVal') {
      const s = frequencyArg as ScheduleVal
      return scheduleVal(s.frequency, action, s.atTime, s.precise)
    }
    const freq = scheduleFrequencyFromId((frequencyArg as StringVal).value)
    if (!freq) {
      throw new ExecutionException(
        `Unknown schedule frequency '${(frequencyArg as StringVal).value}'. Valid options: ${Object.values(ScheduleFrequency).join(', ')}, or use daily_at("HH:mm"), weekly_at("HH:mm")`,
      )
    }
    return scheduleVal(freq, action)
  },
}

const dailyConstant: BuiltinFunction = {
  name: 'daily',
  schema: {},
  call: () => stringVal(ScheduleFrequency.DAILY),
}

const hourlyConstant: BuiltinFunction = {
  name: 'hourly',
  schema: {},
  call: () => stringVal(ScheduleFrequency.HOURLY),
}

const weeklyConstant: BuiltinFunction = {
  name: 'weekly',
  schema: {},
  call: () => stringVal(ScheduleFrequency.WEEKLY),
}

const dailyAtFunction: BuiltinFunction = {
  name: 'daily_at',
  schema: {
    positionals: [{ name: 'time', type: 'string' }],
    named: [{ name: 'precise', type: 'boolean', default: booleanVal(false) }],
  },
  call: (bound) => {
    const timeStr = bound.pos<StringVal>(0).value
    validateTimeFormat(timeStr, 'daily_at')
    const precise = bound.nm<BooleanVal>('precise')!.value
    return scheduleVal(ScheduleFrequency.DAILY, createPlaceholderLambda(), timeStr, precise)
  },
}

const weeklyAtFunction: BuiltinFunction = {
  name: 'weekly_at',
  schema: {
    positionals: [{ name: 'time', type: 'string' }],
    named: [{ name: 'precise', type: 'boolean', default: booleanVal(false) }],
  },
  call: (bound) => {
    const timeStr = bound.pos<StringVal>(0).value
    validateTimeFormat(timeStr, 'weekly_at')
    const precise = bound.nm<BooleanVal>('precise')!.value
    return scheduleVal(ScheduleFrequency.WEEKLY, createPlaceholderLambda(), timeStr, precise)
  },
}

const atFunction: BuiltinFunction = {
  name: 'at',
  schema: { positionals: [{ name: 'datetime', type: 'datetime' }] },
  call: (bound) => scheduleVal(ScheduleFrequency.ONCE, createPlaceholderLambda(), bound.pos<DateTimeVal>(0).value),
}

function validateTimeFormat(time: string, funcName: string): void {
  if (!/^([01]?\d|2[0-3]):([0-5]\d)$/.test(time)) {
    throw new ExecutionException(
      `${funcName}() time must be in HH:mm format (24-hour), got "${time}". Examples: "09:00", "14:30", "00:00"`,
    )
  }
}
